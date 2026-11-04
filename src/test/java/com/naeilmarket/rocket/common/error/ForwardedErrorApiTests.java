package com.naeilmarket.rocket.common.error;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.common.config.SecurityConfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-185: 다른 서버(AI 서버)가 돌려준 오류를 그 상태·code 그대로 공통 오류 응답으로 내보내는지 확인한다(공통 ADR-011).
 * requestId는 AI가 쓴 값이 아니라 backend 요청의 값이어야 한다.
 */
@WebMvcTest(ForwardedErrorApiTests.ThrowingController.class)
@Import({ ForwardedErrorApiTests.ThrowingController.class, SecurityConfig.class })
@WithMockUser
@ExtendWith(OutputCaptureExtension.class)
class ForwardedErrorApiTests {

	@Autowired
	private MockMvc mvc;

	@Test
	@DisplayName("ROC-185: ErrorCode에 없는 code도 AI가 보낸 상태·code·message·details 그대로 응답하고 requestId는 backend 값이다")
	void forwardsStatusCodeMessageAndDetails() throws Exception {
		MvcResult result = this.mvc.perform(get("/test/forwarded/404"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.error.code").value("JOB_NOT_FOUND"))
			.andExpect(jsonPath("$.error.message").value("작업이 없거나 보관 기간이 지났습니다."))
			.andExpect(jsonPath("$.error.details.traceId").value("run-1"))
			.andReturn();
		String requestId = result.getResponse().getHeader("X-Request-Id");
		assertThat(requestId).startsWith("req_");
		assertThat(result.getResponse().getContentAsString()).contains("\"requestId\":\"" + requestId + "\"")
			.doesNotContain("req_from_ai");
	}

	@Test
	@DisplayName("ROC-185: 503 AI_BUDGET_EXCEEDED도 그대로 응답한다")
	void forwardsServiceUnavailable() throws Exception {
		this.mvc.perform(get("/test/forwarded/503"))
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.error.code").value("AI_BUDGET_EXCEEDED"))
			.andExpect(jsonPath("$.error.details").isMap());
	}

	@Test
	@DisplayName("ROC-185: 전달한 오류는 4xx·5xx 모두 WARN 한 줄로 status·code·requestId만 남긴다(스택·AI가 쓴 message는 남기지 않는다)")
	void logsForwardedErrorsAsOneWarnLine(CapturedOutput output) throws Exception {
		this.mvc.perform(get("/test/forwarded/404")).andExpect(status().isNotFound());
		this.mvc.perform(get("/test/forwarded/503")).andExpect(status().isServiceUnavailable());

		assertThat(output.getAll()).contains("WARN")
			.contains("code=JOB_NOT_FOUND")
			.contains("status=404")
			.contains("code=AI_BUDGET_EXCEEDED")
			.contains("status=503")
			.contains("requestId=req_")
			.doesNotContain("ERROR")
			.doesNotContain("\tat ")
			.doesNotContain("작업이 없거나 보관 기간이 지났습니다.");
	}

	@Test
	@DisplayName("ROC-185: backend가 만든 AI_UNAVAILABLE·AI_TIMEOUT도 클라이언트가 원인을 남겼으므로 ERROR 스택 없이 WARN 한 줄이다")
	void logsAiGatewayErrorsAsOneWarnLine(CapturedOutput output) throws Exception {
		this.mvc.perform(get("/test/business/AI_UNAVAILABLE")).andExpect(status().isServiceUnavailable());
		this.mvc.perform(get("/test/business/AI_TIMEOUT")).andExpect(status().isGatewayTimeout());

		assertThat(output.getAll()).contains("WARN")
			.contains("code=AI_UNAVAILABLE")
			.contains("status=503")
			.contains("code=AI_TIMEOUT")
			.contains("status=504")
			.contains("requestId=req_")
			.doesNotContain("ERROR")
			.doesNotContain("\tat ");
	}

	@Test
	@DisplayName("ROC-185: 그 밖의 5xx(INTERNAL_ERROR·UPLOAD_FAILED)는 그대로 ERROR와 스택을 남긴다")
	void otherServerErrorsStillLogErrorWithStack(CapturedOutput output) throws Exception {
		this.mvc.perform(get("/test/business/INTERNAL_ERROR")).andExpect(status().isInternalServerError());
		this.mvc.perform(get("/test/business/UPLOAD_FAILED")).andExpect(status().isBadGateway());

		assertThat(output.getAll()).contains("ERROR")
			.contains("code=INTERNAL_ERROR")
			.contains("code=UPLOAD_FAILED")
			.contains("\tat ");
	}

	@Test
	@DisplayName("ROC-185: AI_UNAVAILABLE는 503, AI_TIMEOUT은 504로 응답한다")
	void newErrorCodesUseGatewayStatuses() throws Exception {
		this.mvc.perform(get("/test/business/AI_UNAVAILABLE"))
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.error.code").value("AI_UNAVAILABLE"))
			.andExpect(jsonPath("$.error.message").value("AI 서버에 연결하지 못했습니다. 잠시 후 다시 시도해 주세요."));
		this.mvc.perform(get("/test/business/AI_TIMEOUT"))
			.andExpect(status().isGatewayTimeout())
			.andExpect(jsonPath("$.error.code").value("AI_TIMEOUT"));
	}

	@Test
	@DisplayName("ROC-185: 상태는 4xx·5xx만, code는 영문 대문자·숫자·밑줄 식별자만 받는다")
	void rejectsInvalidStatusOrCode() {
		assertThatThrownBy(() -> new ForwardedErrorException(HttpStatus.OK, "X", "m", Map.of()))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new ForwardedErrorException(HttpStatus.BAD_REQUEST, "bad code", "m", Map.of()))
			.isInstanceOf(IllegalArgumentException.class);
		assertThat(ForwardedErrorException.isValidCode("AI_BUDGET_EXCEEDED")).isTrue();
		assertThat(ForwardedErrorException.isValidCode("")).isFalse();
		assertThat(ForwardedErrorException.isValidCode(null)).isFalse();
		assertThat(ForwardedErrorException.isValidCode("lower")).isFalse();
	}

	@RestController
	static class ThrowingController {

		@GetMapping("/test/forwarded/404")
		void notFound() {
			throw new ForwardedErrorException(HttpStatus.NOT_FOUND, "JOB_NOT_FOUND", "작업이 없거나 보관 기간이 지났습니다.",
					Map.of("traceId", "run-1"));
		}

		@GetMapping("/test/forwarded/503")
		void unavailable() {
			throw new ForwardedErrorException(HttpStatus.SERVICE_UNAVAILABLE, "AI_BUDGET_EXCEEDED",
					"AI 월 예산 상한에 도달했습니다.", Map.of());
		}

		@GetMapping("/test/business/{code}")
		void business(@PathVariable ErrorCode code) {
			throw new BusinessException(code);
		}

	}

}
