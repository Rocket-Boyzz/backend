package com.naeilmarket.rocket.common.web;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 요청이 끝날 때 접근 로그 한 줄을 INFO로 남긴다(ROC-106).
 *
 * <pre>
 * GET /api/v1/products/{id} 404 12ms code=PRODUCT_NOT_FOUND
 * </pre>
 *
 * <ul>
 * <li>{@link RequestIdFilter} 바로 안쪽에서 돌아 MDC의 requestId가 줄 앞에 붙는다({@code logging.pattern.level}).</li>
 * <li>남기는 것은 메서드, 쿼리스트링을 뺀 경로, 상태, 처리 시간(ms), 오류 code뿐이다. 본문·헤더·쿼리스트링·쿠키에는
 * 비밀번호·사업자등록번호·토큰이 실릴 수 있어 남기지 않는다(API 명세서 §13, ADR-018·019).</li>
 * <li>오류 code는 오류 응답을 만드는 곳이 {@link #recordErrorCode}로 요청 속성에 넣는다.</li>
 * <li>{@code /actuator} 아래 요청(상태 확인)은 주기적으로 들어와 로그를 불리므로 INFO 대신 DEBUG로 남긴다.</li>
 * </ul>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class AccessLogFilter extends OncePerRequestFilter {

	/** 접근 로그 로거 이름. 업무 로그와 따로 레벨을 바꿀 수 있게 패키지 밖 이름을 쓴다. */
	public static final String LOGGER_NAME = "access";

	static final String ERROR_CODE_ATTRIBUTE = AccessLogFilter.class.getName() + ".errorCode";

	/** Actuator 기본 경로(management.endpoints.web.base-path 기본값). */
	private static final String ACTUATOR_PATH = "/actuator";

	private static final Logger accessLogger = LoggerFactory.getLogger(LOGGER_NAME);

	private static final Logger logger = LoggerFactory.getLogger(AccessLogFilter.class);

	/**
	 * 이 요청의 오류 응답 code를 접근 로그에 남기도록 기록한다. 오류 응답을 만드는 곳(GlobalExceptionHandler,
	 * Security 단계 401·403 응답)에서 부른다.
	 */
	public static void recordErrorCode(HttpServletRequest request, String code) {
		request.setAttribute(ERROR_CODE_ATTRIBUTE, code);
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		long start = System.nanoTime();
		boolean failed = true;
		try {
			chain.doFilter(request, response);
			failed = false;
		}
		catch (IOException | ServletException | RuntimeException | Error ex) {
			// 예외 처리기(GlobalExceptionHandler)에 닿기 전(필터 등)에 난 예외. 컨테이너의 오류 로그에는 requestId가 없어
			// 여기서 requestId와 함께 남기고 그대로 다시 던진다.
			logger.error("Request failed outside the exception handler", ex);
			throw ex;
		}
		finally {
			long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
			// 예외가 밖으로 나가면 응답 상태는 아직 정해지지 않았고, 컨테이너가 500으로 응답한다.
			int status = (failed && !response.isCommitted()) ? HttpStatus.INTERNAL_SERVER_ERROR.value()
					: response.getStatus();
			String path = request.getRequestURI();
			String line = line(request.getMethod(), path, status, elapsedMs, request.getAttribute(ERROR_CODE_ATTRIBUTE));
			if (isActuator(path)) {
				accessLogger.debug(line);
			}
			else {
				accessLogger.info(line);
			}
		}
	}

	private static boolean isActuator(String path) {
		return path.equals(ACTUATOR_PATH) || path.startsWith(ACTUATOR_PATH + "/");
	}

	static String line(String method, String path, int status, long elapsedMs, Object errorCode) {
		String line = method + " " + path + " " + status + " " + elapsedMs + "ms";
		return (errorCode != null) ? line + " code=" + errorCode : line;
	}

}
