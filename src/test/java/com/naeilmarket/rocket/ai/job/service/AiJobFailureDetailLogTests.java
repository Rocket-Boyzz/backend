package com.naeilmarket.rocket.ai.job.service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import com.naeilmarket.rocket.ai.client.AiJobError;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-213: 실패 원인 로그 {@code AI_JOB_FAILURE_DETAIL}의 형식. 이벤트 이름 + key=value 한 줄이고, AI가 준 문자열(코드·traceId·사유)은 식별자
 * 모양일 때만 그대로 남긴다.
 */
@ExtendWith(OutputCaptureExtension.class)
class AiJobFailureDetailLogTests {

	private static StoredAiJob failed(String traceId, AiJobError error) {
		return new StoredAiJob("job-d1", "insight", UUID.randomUUID(), AiJobStatus.FAILED, traceId, null,
				Instant.parse("2026-11-09T03:00:00Z"), null, error, null);
	}

	@Test
	@DisplayName("ROC-213: jobId·type·traceId·AI 코드·사용자 코드·사유 종류·requestId를 한 줄에 남긴다")
	void formatsOneLine(CapturedOutput output) {
		AiJobError error = new AiJobError("INSIGHT_VALIDATION_FAILED", "원문", Map.of("attempts", 3, "failedAttempts",
				List.of(Map.of("attempt", 1, "reasons", List.of("schema: 응답 조각")), Map.of("attempt", 2, "reasons", List.of("llm: Timeout")))));

		AiJobLog.insightFailureDetail(failed("run-9", error), "INSIGHT_FAILED", "req_00000000007a");

		assertThat(output.getAll().lines().filter((line) -> line.contains("AI_JOB_FAILURE_DETAIL")).toList())
			.singleElement()
			.satisfies((line) -> assertThat(line)
				.contains("AI_JOB_FAILURE_DETAIL jobId=job-d1 type=insight traceId=run-9 aiCode=INSIGHT_VALIDATION_FAILED "
						+ "userCode=INSIGHT_FAILED reasons=1:schema,2:llm:Timeout requestId=req_00000000007a")
				.doesNotContain("응답 조각")
				.doesNotContain("원문"));
	}

	@Test
	@DisplayName("ROC-213: 식별자 모양이 아닌 AI 코드·traceId는 (unrecognized)로 남겨 줄바꿈으로 가짜 줄을 만들 수 없고, 모르는 값은 null이다")
	void unrecognizedAndMissingValues(CapturedOutput output) {
		AiJobError forged = new AiJobError("AI_UNAVAILABLE\nAI_JOB_FORGED jobId=evil", "x", Map.of());

		AiJobLog.insightFailureDetail(failed("run 1\nAI_JOB_FORGED2", forged), "INSIGHT_FAILED", "req_00000000007b");
		AiJobLog.insightFailureDetail(failed(null, null), "INSIGHT_FAILED", "req_00000000007c");

		assertThat(output.getAll().lines().filter((line) -> line.startsWith("AI_JOB_FORGED"))).isEmpty();
		assertThat(output.getAll()).contains("traceId=(unrecognized) aiCode=(unrecognized) userCode=INSIGHT_FAILED reasons=none")
			.contains("traceId=null aiCode=null userCode=INSIGHT_FAILED reasons=none")
			.doesNotContain("evil");
	}

}
