package com.naeilmarket.rocket.common.web;

import java.io.IOException;
import java.util.UUID;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.MDC;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 요청마다 requestId를 만든다(API 명세서 공통 규칙 「요청 추적」).
 * 오류 응답, 로그(MDC), 응답 헤더 X-Request-Id에 같은 값을 쓰고,
 * 나중에 AI 서버를 부를 때도 이 값을 X-Request-Id로 넘긴다.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestIdFilter extends OncePerRequestFilter {

	public static final String HEADER = "X-Request-Id";

	public static final String ATTRIBUTE = RequestIdFilter.class.getName() + ".requestId";

	private static final String MDC_KEY = "requestId";

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String requestId = newRequestId();
		request.setAttribute(ATTRIBUTE, requestId);
		response.setHeader(HEADER, requestId);
		MDC.put(MDC_KEY, requestId);
		try {
			chain.doFilter(request, response);
		}
		finally {
			MDC.remove(MDC_KEY);
		}
	}

	/**
	 * 새 requestId({@code req_} + 16진수 12자). 요청 밖(백그라운드 스레드)에서 AI 서버를 부를 때도 같은 형식을 쓴다.
	 */
	public static String newRequestId() {
		return "req_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
	}

	public static String currentRequestId(HttpServletRequest request) {
		Object value = request.getAttribute(ATTRIBUTE);
		return (value != null) ? value.toString() : null;
	}

}
