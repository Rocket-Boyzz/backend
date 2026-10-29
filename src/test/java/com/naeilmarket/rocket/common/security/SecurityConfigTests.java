package com.naeilmarket.rocket.common.security;

import java.util.Map;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.web.servlet.HandlerExceptionResolver;

import com.naeilmarket.rocket.common.web.RequestIdFilter;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 401·403 처리기가 GlobalExceptionHandler를 거치지 못할 때(예외 처리기가 null을 돌려줄 때)도
 * 공통 오류 형식 JSON을 직접 쓰는지 확인한다.
 */
class SecurityConfigTests {

	private static final HandlerExceptionResolver UNRESOLVED = (request, response, handler, ex) -> null;

	private final SecurityConfig config = new SecurityConfig();

	@Test
	@DisplayName("예외 처리기가 처리하지 못하면 401 UNAUTHORIZED 공통 오류 형식을 직접 쓴다")
	void entryPointFallbackWritesCommonFormat() throws Exception {
		MockHttpServletRequest request = request("req_fallback0001");
		MockHttpServletResponse response = new MockHttpServletResponse();

		this.config.authenticationEntryPoint(UNRESOLVED)
			.commence(request, response, new InsufficientAuthenticationException("no token"));

		assertThat(response.getStatus()).isEqualTo(401);
		assertThat(response.getContentType()).startsWith("application/json");
		Map<String, Object> error = JsonPath.read(response.getContentAsString(), "$.error");
		assertThat(error).containsEntry("code", "UNAUTHORIZED")
			.containsEntry("message", "로그인이 필요합니다.")
			.containsEntry("requestId", "req_fallback0001")
			.containsEntry("details", Map.of());
	}

	@Test
	@DisplayName("예외 처리기가 처리하지 못하면 403 FORBIDDEN 공통 오류 형식을 직접 쓴다")
	void accessDeniedFallbackWritesCommonFormat() throws Exception {
		MockHttpServletRequest request = request("req_fallback0002");
		MockHttpServletResponse response = new MockHttpServletResponse();

		this.config.accessDeniedHandler(UNRESOLVED).handle(request, response, new AccessDeniedException("denied"));

		assertThat(response.getStatus()).isEqualTo(403);
		assertThat(response.getContentType()).startsWith("application/json");
		Map<String, Object> error = JsonPath.read(response.getContentAsString(), "$.error");
		assertThat(error).containsEntry("code", "FORBIDDEN")
			.containsEntry("message", "접근 권한이 없습니다.")
			.containsEntry("requestId", "req_fallback0002");
	}

	@Test
	@DisplayName("가상 주문·행동 이벤트 경로의 접근 거부는 403 CONSUMER_ONLY 공통 오류 형식이다")
	void accessDeniedOnConsumerOnlyPath() throws Exception {
		for (String path : new String[] { "/api/v1/virtual-orders", "/api/v1/virtual-orders/abc", "/api/v1/events" }) {
			MockHttpServletRequest request = request("req_fallback0003");
			request.setRequestURI(path);
			MockHttpServletResponse response = new MockHttpServletResponse();

			this.config.accessDeniedHandler(UNRESOLVED).handle(request, response, new AccessDeniedException("denied"));

			assertThat(response.getStatus()).isEqualTo(403);
			Map<String, Object> error = JsonPath.read(response.getContentAsString(), "$.error");
			assertThat(error).containsEntry("code", "CONSUMER_ONLY")
				.containsEntry("message", "소비자 계정만 이용할 수 있습니다.")
				.containsEntry("requestId", "req_fallback0003");
		}
	}

	@Test
	@DisplayName("requestId가 없으면 null로 쓴다")
	void fallbackWithoutRequestId() throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();

		this.config.authenticationEntryPoint(UNRESOLVED)
			.commence(new MockHttpServletRequest(), response, new InsufficientAuthenticationException("no token"));

		Map<String, Object> error = JsonPath.read(response.getContentAsString(), "$.error");
		assertThat(error).containsEntry("requestId", null).containsEntry("code", "UNAUTHORIZED");
	}

	private static MockHttpServletRequest request(String requestId) {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/test/protected");
		request.addHeader(HttpHeaders.ACCEPT, "text/html");
		request.setAttribute(RequestIdFilter.ATTRIBUTE, requestId);
		return request;
	}

}
