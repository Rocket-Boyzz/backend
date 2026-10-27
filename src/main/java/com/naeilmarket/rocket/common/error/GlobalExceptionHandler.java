package com.naeilmarket.rocket.common.error;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.context.MessageSourceResolvable;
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

import com.naeilmarket.rocket.common.web.RequestIdFilter;

/**
 * 모든 오류를 API 명세서의 공통 오류 형식으로 돌려준다.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

	private static final Logger logger = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	@ExceptionHandler(BusinessException.class)
	ResponseEntity<ErrorResponse> handleBusiness(BusinessException ex, HttpServletRequest request) {
		return respond(ex.getErrorCode(), ex.getMessage(), ex.getDetails(), request);
	}

	@ExceptionHandler(MethodArgumentNotValidException.class)
	ResponseEntity<ErrorResponse> handleBodyValidation(MethodArgumentNotValidException ex,
			HttpServletRequest request) {
		List<Map<String, String>> fields = ex.getBindingResult()
			.getFieldErrors()
			.stream()
			.map((error) -> field(error.getField(), error.getDefaultMessage()))
			.toList();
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
		return respond(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(), Map.of("fields", fields), request);
	}

	@ExceptionHandler({ MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class,
			HttpMessageNotReadableException.class })
	ResponseEntity<ErrorResponse> handleBadRequest(Exception ex, HttpServletRequest request) {
		return respond(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(), Map.of(), request);
	}

	@ExceptionHandler(NoResourceFoundException.class)
	ResponseEntity<ErrorResponse> handleNotFound(NoResourceFoundException ex, HttpServletRequest request) {
		return respond(ErrorCode.NOT_FOUND, ErrorCode.NOT_FOUND.message(), Map.of(), request);
	}

	@ExceptionHandler(HttpRequestMethodNotSupportedException.class)
	ResponseEntity<ErrorResponse> handleMethodNotAllowed(HttpRequestMethodNotSupportedException ex,
			HttpServletRequest request) {
		return respond(ErrorCode.METHOD_NOT_ALLOWED, ErrorCode.METHOD_NOT_ALLOWED.message(), Map.of(), request);
	}

	@ExceptionHandler(Exception.class)
	ResponseEntity<ErrorResponse> handleUnexpected(Exception ex, HttpServletRequest request) {
		logger.error("Unhandled exception", ex);
		return respond(ErrorCode.INTERNAL_ERROR, ErrorCode.INTERNAL_ERROR.message(), Map.of(), request);
	}

	private ResponseEntity<ErrorResponse> respond(ErrorCode code, String message, Map<String, Object> details,
			HttpServletRequest request) {
		ErrorResponse body = ErrorResponse.of(code.name(), message, RequestIdFilter.currentRequestId(request),
				details);
		return ResponseEntity.status(code.status()).body(body);
	}

	private static Map<String, String> field(String name, String reason) {
		return Map.of("field", (name != null) ? name : "", "reason", (reason != null) ? reason : "");
	}

	private static String message(MessageSourceResolvable error) {
		return error.getDefaultMessage();
	}

}
