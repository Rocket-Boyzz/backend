package com.naeilmarket.rocket.ideaanalysis.controller;

import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import com.naeilmarket.rocket.common.security.AccountRole;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-213: 사용자용 오류 코드 매핑은 인사이트에만 적용한다. 1차 아이디어 분석은 FE가 AI 코드로 읽으므로 FAILED 작업 조회가 AI의 code·message·details(failedAttempts
 * 포함)를 그대로 주고, 인사이트용 원인 로그({@code AI_JOB_FAILURE_DETAIL})는 남기지 않는다. 운영자 알림 {@code AI_JOB_FAILED}는 그대로 한 번이다.
 */
@ExtendWith(OutputCaptureExtension.class)
class IdeaAnalysisFailedErrorApiTests extends IdeaAnalysisApiTestSupport {

	@Test
	@DisplayName("ROC-213: 1차 분석의 FAILED 오류는 AI의 code·message·details(failedAttempts 포함)를 그대로 주고 원인 로그는 남기지 않는다")
	void failedIdeaAnalysisKeepsAiError(CapturedOutput output) throws Exception {
		UUID companyId = insertCompany();
		insertLeafWithCode("봉지라면-" + UUID.randomUUID());
		aiAccepts("CREATED");
		String jobId = submit(companyId, "트러플 향을 더한 짜장 봉지라면");
		this.ai.respond("GET", "/ai/v1/jobs/" + jobId, 200, "{\"jobId\":\"" + jobId
				+ "\",\"type\":\"idea_analysis\",\"status\":\"FAILED\",\"traceId\":\"run-i1\",\"error\":{\"code\":\"INSIGHT_VALIDATION_FAILED\","
				+ "\"message\":\"AI가 쓴 문장\",\"details\":{\"attempts\":3,\"failedAttempts\":[{\"attempt\":1,\"reasons\":[\"schema: x\"]}]}}}");

		this.mvc.perform(as(get(AI_JOBS + jobId), companyId, AccountRole.COMPANY))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("FAILED"))
			.andExpect(jsonPath("$.error.code").value("INSIGHT_VALIDATION_FAILED"))
			.andExpect(jsonPath("$.error.message").value("AI가 쓴 문장"))
			.andExpect(jsonPath("$.error.details.attempts").value(3))
			.andExpect(jsonPath("$.error.details.failedAttempts[0].attempt").value(1))
			.andExpect(jsonPath("$.error.details.failedAttempts[0].reasons[0]").value("schema: x"));

		assertThat(output.getAll()).contains("AI_JOB_FAILED jobId=" + jobId + " ").doesNotContain("AI_JOB_FAILURE_DETAIL");
	}

}
