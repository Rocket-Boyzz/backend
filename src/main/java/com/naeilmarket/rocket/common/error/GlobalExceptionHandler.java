package com.naeilmarket.rocket.common.error;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.apache.tomcat.util.http.InvalidParameterException;

import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import com.naeilmarket.rocket.common.web.AccessLogFilter;
import com.naeilmarket.rocket.common.web.RequestIdFilter;

/**
 * 모든 오류를 API 명세서의 공통 오류 형식으로 돌려준다.
 *
 * <p>로그(ROC-106): 4xx는 WARN으로 {@code code}와 원인만, 5xx는 ERROR로 {@code code}와 스택을 남긴다. 줄 앞의
 * requestId(MDC)로 접근 로그와 이어 찾는다. 원인은 ErrorCode 메시지(서버가 정한 문구)나 예외 클래스 이름이다.
 * Spring·Jackson 예외 메시지에는 요청 값(본문·쿼리 값)이 들어갈 수 있어 남기지 않고, {@code details}와 검증 오류의
 * 입력 값도 남기지 않는다(필드 이름만). 응답 code는 {@link AccessLogFilter}가 접근 로그에 붙이도록 요청 속성에 둔다.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

	private static final Logger logger = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	@ExceptionHandler(BusinessException.class)
	ResponseEntity<ErrorResponse> handleBusiness(BusinessException ex, HttpServletRequest request) {
		ErrorCode code = ex.getErrorCode();
		if (isUpstreamFailure(code)) {
			// AI 서버 호출 실패는 클라이언트가 이미 원인(연결·시간 초과·형식 이상)을 WARN으로 남겼다. 스택 없이 한 줄만 남긴다.
			logger.warn("code={} status={} requestId={}", code.name(), code.status().value(),
					RequestIdFilter.currentRequestId(request));
		}
		else if (code.status().is5xxServerError()) {
			logger.error("code={} reason={}", code.name(), ex.getMessage(), ex);
		}
		else {
			logger.warn("code={} reason={}", code.name(), ex.getMessage());
		}
		return respond(code, ex.getMessage(), ex.getDetails(), request);
	}

	/**
	 * 다른 서버(AI 서버)가 공통 오류 형식으로 돌려준 오류를 그 상태·code·message·details 그대로 내보낸다(공통 ADR-011).
	 * requestId는 backend 요청의 값이다. 로그에는 상태와 code만 남기고 상대 서버가 쓴 message·details는 남기지 않는다.
	 */
	@ExceptionHandler(ForwardedErrorException.class)
	ResponseEntity<ErrorResponse> handleForwarded(ForwardedErrorException ex, HttpServletRequest request) {
		// 4xx·5xx 모두 WARN 한 줄이다. 상대 서버가 정한 오류를 그대로 전달하는 것이라 이 서버의 장애가 아니다.
		logger.warn("code={} status={} requestId={} reason=forwarded from upstream", ex.getCode(),
				ex.getStatus().value(), RequestIdFilter.currentRequestId(request));
		return respond(ex.getStatus(), ex.getCode(), ex.getMessage(), ex.getDetails(), request);
	}

	private static boolean isUpstreamFailure(ErrorCode code) {
		return code == ErrorCode.AI_UNAVAILABLE || code == ErrorCode.AI_TIMEOUT;
	}

	@ExceptionHandler(MethodArgumentNotValidException.class)
	ResponseEntity<ErrorResponse> handleBodyValidation(MethodArgumentNotValidException ex,
			HttpServletRequest request) {
		List<Map<String, String>> fields = ex.getBindingResult()
			.getFieldErrors()
			.stream()
			.map((error) -> field(error.getField(), error.getDefaultMessage()))
			.toList();
		warnInvalidInput(ex, fields);
		return respond(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(), Map.of("fields", fields), request);
	}

	@ExceptionHandler(HandlerMethodValidationException.class)
	ResponseEntity<ErrorResponse> handleParameterValidation(HandlerMethodValidationException ex,
			HttpServletRequest request) {
		List<Map<String, String>> fields = ex.getParameterValidationResults()
			.stream()
			.flatMap((result) -> result.getResolvableErrors()
				.stream()
				.map((error) -> field(result.getMethodParameter().getParameterName(), message(error))))
			.toList();
		warnInvalidInput(ex, fields);
		return respond(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(), Map.of("fields", fields), request);
	}

	// InvalidParameterException: Tomcat이 잘못된 쿼리 문자열(예: name=%)을 해석하지 못할 때 낸다.
	@ExceptionHandler({ MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class,
			HttpMessageNotReadableException.class, InvalidParameterException.class })
	ResponseEntity<ErrorResponse> handleBadRequest(Exception ex, HttpServletRequest request) {
		warnByType(ErrorCode.INVALID_INPUT, ex);
		return respond(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(), Map.of(), request);
	}

	@ExceptionHandler(NoResourceFoundException.class)
	ResponseEntity<ErrorResponse> handleNotFound(NoResourceFoundException ex, HttpServletRequest request) {
		warnByType(ErrorCode.NOT_FOUND, ex);
		return respond(ErrorCode.NOT_FOUND, ErrorCode.NOT_FOUND.message(), Map.of(), request);
	}

	@ExceptionHandler(HttpRequestMethodNotSupportedException.class)
	ResponseEntity<ErrorResponse> handleMethodNotAllowed(HttpRequestMethodNotSupportedException ex,
			HttpServletRequest request) {
		warnByType(ErrorCode.METHOD_NOT_ALLOWED, ex);
		return respond(ErrorCode.METHOD_NOT_ALLOWED, ErrorCode.METHOD_NOT_ALLOWED.message(), Map.of(), request);
	}

	@ExceptionHandler(Exception.class)
	ResponseEntity<ErrorResponse> handleUnexpected(Exception ex, HttpServletRequest request) {
		// Spring MVC 예외(415·406, 바인딩 오류, ResponseStatusException 등)는 스스로 상태를 갖고 있다.
		// 공통 상태 표에 없는 상태도 그대로 두고 본문만 공통 형식으로 맞춘다.
		// ErrorCode에 없는 4xx(예: 413)는 입력 형식 위반(400)으로 돌려준다. 5xx는 상태와 관계없이 500 INTERNAL_ERROR다.
		if (ex instanceof org.springframework.web.ErrorResponse errorResponse) {
			HttpStatusCode status = errorResponse.getStatusCode();
			ErrorCode code = ErrorCode.fromStatus(status.value());
			if (code == null && status.is4xxClientError()) {
				code = ErrorCode.INVALID_INPUT;
			}
			// 5xx 상태는 아래에서 500 INTERNAL_ERROR와 ERROR 로그로 처리한다(ADR 2026-10-28-unlisted-http-status).
			if (code != null && status.is4xxClientError()) {
				warnByType(code, ex);
				return respond(code, code.message(), Map.of(), request);
			}
		}
		logger.error("code={} Unhandled exception", ErrorCode.INTERNAL_ERROR.name(), ex);
		return respond(ErrorCode.INTERNAL_ERROR, ErrorCode.INTERNAL_ERROR.message(), Map.of(), request);
	}

	private ResponseEntity<ErrorResponse> respond(ErrorCode code, String message, Map<String, Object> details,
			HttpServletRequest request) {
		return respond(code.status(), code.name(), message, details, request);
	}

	private ResponseEntity<ErrorResponse> respond(HttpStatusCode status, String code, String message,
			Map<String, Object> details, HttpServletRequest request) {
		AccessLogFilter.recordErrorCode(request, code);
		ErrorResponse body = ErrorResponse.of(code, message, RequestIdFilter.currentRequestId(request), details);
		// Accept가 JSON을 허용하지 않아도 오류는 JSON으로 쓴다. 지정하지 않으면 형식 협상에 실패해
		// 빈 본문이나 Whitelabel 페이지가 나간다.
		return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
	}

	/**
	 * 원인은 예외 클래스 이름만 남긴다. 메시지에 요청 값이 들어가는 예외가 있다(예: 타입 변환 실패의 입력 값, JSON 파싱
	 * 오류의 본문 일부, ResponseStatusException의 사유 문구).
	 */
	private static void warnByType(ErrorCode code, Exception ex) {
		logger.warn("code={} reason={}", code.name(), ex.getClass().getSimpleName());
	}

	/**
	 * 검증 오류는 오류가 난 필드 이름만 남긴다. 거부 사유 문구(Bean Validation 메시지)에 입력 값이 들어갈 수 있다.
	 */
	private static void warnInvalidInput(Exception ex, List<Map<String, String>> fields) {
		List<String> names = fields.stream().map((field) -> field.get("field")).distinct().toList();
		logger.warn("code={} reason={} fields={}", ErrorCode.INVALID_INPUT.name(), ex.getClass().getSimpleName(),
				names);
	}

	private static Map<String, String> field(String name, String reason) {
		return Map.of("field", (name != null) ? name : "", "reason", (reason != null) ? reason : "");
	}

	private static String message(MessageSourceResolvable error) {
		return error.getDefaultMessage();
	}

}
