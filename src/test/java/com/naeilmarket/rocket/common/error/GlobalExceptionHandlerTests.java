package com.naeilmarket.rocket.common.error;

import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.naeilmarket.rocket.common.security.SecurityConfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 예외 종류마다 공통 상태 표의 HTTP 상태와 code가 나오는지, 오류 본문의 requestId가
 * X-Request-Id 응답 헤더와 같은지 확인한다.
 */
// 테스트 경로(/test/**)는 공개 경로가 아니라 인증된 사용자로 부른다. 보안 설정은 실제 것을 그대로 쓴다.
@WebMvcTest(GlobalExceptionHandlerTests.ThrowingController.class)
@Import({ GlobalExceptionHandlerTests.ThrowingController.class, SecurityConfig.class })
@WithMockUser
class GlobalExceptionHandlerTests {

	@Autowired
	private MockMvc mvc;

	// 기대 상태는 ErrorCode가 아니라 공통 상태 표(ADR-011)에서 옮겨 고정한다.
	@ParameterizedTest
	@CsvSource({ "INVALID_INPUT,400", "UNAUTHORIZED,401", "FORBIDDEN,403", "NOT_FOUND,404", "CONFLICT,409",
			"INTERNAL_ERROR,500" })
	@DisplayName("BusinessException은 공통 상태 표의 HTTP 상태와 code로 응답한다")
	void businessExceptionUsesCommonStatus(ErrorCode code, int expectedStatus) throws Exception {
		MvcResult result = this.mvc.perform(get("/test/business/{code}", code.name()))
			.andExpect(status().is(expectedStatus))
			.andExpect(jsonPath("$.error.code").value(code.name()))
			.andExpect(jsonPath("$.error.message").value(code.message()))
			.andExpect(jsonPath("$.error.details").isMap())
			.andReturn();
		assertRequestIdMatchesHeader(result);
	}

	@Test
	@DisplayName("BusinessException의 메시지와 details를 그대로 전달한다")
	void businessExceptionKeepsMessageAndDetails() throws Exception {
		MvcResult result = this.mvc.perform(get("/test/conflict-with-details"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.error.code").value("CONFLICT"))
			.andExpect(jsonPath("$.error.message").value("이미 처리된 요청입니다."))
			.andExpect(jsonPath("$.error.details.reviewId").value("r-1"))
			.andReturn();
		assertRequestIdMatchesHeader(result);
	}

	@Test
	@DisplayName("예상하지 못한 예외는 500 INTERNAL_ERROR로 응답하고 원인을 노출하지 않는다")
	void unexpectedExceptionReturnsInternalError() throws Exception {
		MvcResult result = this.mvc.perform(get("/test/unexpected"))
			.andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.error.code").value("INTERNAL_ERROR"))
			.andExpect(jsonPath("$.error.message").value(ErrorCode.INTERNAL_ERROR.message()))
			.andReturn();
		assertThat(result.getResponse().getContentAsString()).doesNotContain("secret-cause");
		assertRequestIdMatchesHeader(result);
	}

	@Test
	@DisplayName("지원하지 않는 메서드는 405 METHOD_NOT_ALLOWED로 응답한다")
	void unsupportedMethodReturnsMethodNotAllowed() throws Exception {
		MvcResult result = this.mvc.perform(delete("/test/unexpected"))
			.andExpect(status().isMethodNotAllowed())
			.andExpect(jsonPath("$.error.code").value("METHOD_NOT_ALLOWED"))
			.andReturn();
		assertRequestIdMatchesHeader(result);
	}

	@Test
	@DisplayName("경로 변수 타입이 틀리면 400 INVALID_INPUT으로 응답한다")
	void typeMismatchReturnsInvalidInput() throws Exception {
		MvcResult result = this.mvc.perform(get("/test/numbers/{number}", "abc"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
			.andReturn();
		assertRequestIdMatchesHeader(result);
	}

	@Test
	@DisplayName("필수 헤더가 없으면 400 INVALID_INPUT으로 응답한다")
	void missingHeaderReturnsInvalidInput() throws Exception {
		MvcResult result = this.mvc.perform(post("/test/with-header"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
			.andReturn();
		assertRequestIdMatchesHeader(result);
	}

	@Test
	@DisplayName("지원하지 않는 Content-Type은 415 UNSUPPORTED_MEDIA_TYPE으로 응답한다")
	void unsupportedMediaTypeKeepsSpringStatus() throws Exception {
		MvcResult result = this.mvc
			.perform(post("/test/json-body").contentType(MediaType.TEXT_PLAIN).content("plain"))
			.andExpect(status().isUnsupportedMediaType())
			.andExpect(jsonPath("$.error.code").value("UNSUPPORTED_MEDIA_TYPE"))
			.andReturn();
		assertRequestIdMatchesHeader(result);
	}

	@Test
	@DisplayName("JSON을 받지 않는 Accept는 406 NOT_ACCEPTABLE을 JSON 본문으로 응답한다")
	void notAcceptableReturnsJsonBody() throws Exception {
		MvcResult result = this.mvc.perform(get("/test/numbers/{number}", 1).accept(MediaType.APPLICATION_XML))
			.andExpect(status().isNotAcceptable())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
			.andExpect(jsonPath("$.error.code").value("NOT_ACCEPTABLE"))
			.andReturn();
		assertRequestIdMatchesHeader(result);
	}

	@Test
	@DisplayName("Accept가 HTML이어도 검증 오류는 공통 형식 JSON으로 응답한다")
	void validationErrorIsJsonEvenForHtmlAccept() throws Exception {
		MvcResult result = this.mvc
			.perform(post("/test/validated").contentType(MediaType.APPLICATION_JSON)
				.accept(MediaType.TEXT_HTML)
				.content("{\"name\":\"\"}"))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
			.andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
			.andExpect(jsonPath("$.error.details.fields[0].field").value("name"))
			.andReturn();
		assertRequestIdMatchesHeader(result);
	}

	@Test
	@DisplayName("ResponseStatusException은 지정한 상태를 유지하고 공통 형식으로 응답한다")
	void responseStatusExceptionKeepsStatus() throws Exception {
		MvcResult result = this.mvc.perform(get("/test/response-status"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.error.code").value("CONFLICT"))
			.andReturn();
		assertRequestIdMatchesHeader(result);
	}

	private static void assertRequestIdMatchesHeader(MvcResult result) throws Exception {
		String requestId = result.getResponse().getHeader("X-Request-Id");
		assertThat(requestId).startsWith("req_");
		assertThat(result.getResponse().getContentAsString()).contains("\"requestId\":\"" + requestId + "\"");
	}

	@RestController
	static class ThrowingController {

		@GetMapping("/test/business/{code}")
		void business(@PathVariable ErrorCode code) {
			throw new BusinessException(code);
		}

		@GetMapping("/test/conflict-with-details")
		void conflictWithDetails() {
			throw new BusinessException(ErrorCode.CONFLICT, "이미 처리된 요청입니다.", Map.of("reviewId", "r-1"));
		}

		@GetMapping("/test/unexpected")
		void unexpected() {
			throw new IllegalStateException("secret-cause");
		}

		@GetMapping("/test/numbers/{number}")
		int number(@PathVariable int number) {
			return number;
		}

		@PostMapping("/test/with-header")
		void withHeader(@RequestHeader("Idempotency-Key") String idempotencyKey) {
		}

		@PostMapping("/test/json-body")
		void jsonBody(@RequestBody Map<String, Object> body) {
		}

		@PostMapping("/test/validated")
		void validated(@Valid @RequestBody NameRequest request) {
		}

		@GetMapping("/test/response-status")
		void responseStatus() {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "secret-reason");
		}

		record NameRequest(@NotBlank String name) {
		}

	}

}
