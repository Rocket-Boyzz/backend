package com.naeilmarket.rocket.common.web;

import jakarta.servlet.ServletException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ROC-106 접근 로그 필터 단위 동작. 예외 처리기에 닿기 전에 난 예외처럼 필터 체인 밖으로 나가는 경우를 확인한다.
 */
@ExtendWith(OutputCaptureExtension.class)
class AccessLogFilterTests {

	private final AccessLogFilter filter = new AccessLogFilter();

	@Test
	@DisplayName("ROC-106 접근 로그 형식은 '메서드 경로 상태 시간ms'이고 오류 code가 있으면 끝에 붙는다")
	void lineFormat() {
		assertThat(AccessLogFilter.line("GET", "/api/v1/products", 200, 12, null))
			.isEqualTo("GET /api/v1/products 200 12ms");
		assertThat(AccessLogFilter.line("GET", "/api/v1/products/1", 404, 3, "PRODUCT_NOT_FOUND"))
			.isEqualTo("GET /api/v1/products/1 404 3ms code=PRODUCT_NOT_FOUND");
	}

	@Test
	@DisplayName("ROC-106 필터 체인 밖으로 예외가 나가면 ERROR와 스택, 상태 500 접근 로그를 남기고 예외를 그대로 던진다")
	void logsExceptionEscapingTheChain(CapturedOutput output) {
		MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/events");
		request.setQueryString("secret=query-value");

		assertThatThrownBy(() -> this.filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
			throw new ServletException("filter-failure");
		})).isInstanceOf(ServletException.class).hasMessage("filter-failure");

		assertThat(output.getAll()).contains("ERROR")
			.contains("Request failed outside the exception handler")
			.contains("jakarta.servlet.ServletException: filter-failure")
			.containsPattern("access\\s+: POST /api/v1/events 500 \\d+ms")
			.doesNotContain("query-value");
	}

}
