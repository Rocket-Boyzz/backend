package com.naeilmarket.rocket.ai.job.service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.naeilmarket.rocket.ai.client.AiJobError;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;
import com.naeilmarket.rocket.common.error.ErrorCode;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-213: 실패한 인사이트 작업의 AI 오류를 사용자용 오류(code·고정 문구·details)로 바꾸는 규칙. NO_DATA만 표본 부족이고, 모르는 코드와 코드 없음을 포함한
 * 나머지는 모두 INSIGHT_FAILED다. AI가 쓴 message·failedAttempts는 결과에 없다.
 */
class InsightFailureMapperTests {

	private static final Instant AT = Instant.parse("2026-11-09T03:00:00Z");

	private static final String INSIGHT_FAILED_MESSAGE = "인사이트를 만들지 못했습니다. 잠시 후 다시 시도해 주세요.";

	private static StoredAiJob failed(String traceId, AiJobError error) {
		return new StoredAiJob("job-1", "insight", UUID.randomUUID(), AiJobStatus.FAILED, traceId, null, AT, null, error,
				null);
	}

	private static AiJobError error(String code, String message, Map<String, Object> details) {
		return new AiJobError(code, message, details);
	}

	// ===== 코드 매핑 =====

	@Test
	@DisplayName("ROC-213: AI의 NO_DATA는 표본 부족 NO_DATA로, 접수 때 거절과 같은 문구를 쓴다")
	void noDataMapsToNoData() {
		AiJobError mapped = InsightFailureMapper.userError(failed("run-1", error("NO_DATA", "원문 메시지", Map.of())));

		assertThat(mapped.code()).isEqualTo("NO_DATA");
		assertThat(mapped.message()).isEqualTo(ErrorCode.NO_DATA.message()).isEqualTo("아직 수집된 반응이 없습니다.");
	}

	@Test
	@DisplayName("ROC-213: AI_UNAVAILABLE·INSIGHT_VALIDATION_FAILED·INTERNAL_ERROR와 모르는 코드는 모두 INSIGHT_FAILED다")
	void everythingElseMapsToInsightFailed() {
		for (String aiCode : List.of("AI_UNAVAILABLE", "INSIGHT_VALIDATION_FAILED", "INTERNAL_ERROR", "SOMETHING_NEW",
				"no_data", "NO_DATA ", "AI_TIMEOUT")) {
			AiJobError mapped = InsightFailureMapper.userError(failed("run-1", error(aiCode, "원문", Map.of())));

			assertThat(mapped.code()).as(aiCode).isEqualTo("INSIGHT_FAILED");
			assertThat(mapped.message()).as(aiCode).isEqualTo(INSIGHT_FAILED_MESSAGE);
		}
	}

	@Test
	@DisplayName("ROC-213: AI가 code를 주지 않았거나 error 자체를 주지 않아도 INSIGHT_FAILED다")
	void missingCodeOrErrorMapsToInsightFailed() {
		assertThat(InsightFailureMapper.userError(failed("run-1", error(null, "원문", Map.of()))).code())
			.isEqualTo("INSIGHT_FAILED");
		assertThat(InsightFailureMapper.userError(failed("run-1", null)).code()).isEqualTo("INSIGHT_FAILED");
		assertThat(InsightFailureMapper.userCode(null)).isEqualTo("INSIGHT_FAILED");
		assertThat(InsightFailureMapper.userCode(error(null, null, null))).isEqualTo("INSIGHT_FAILED");
	}

	@Test
	@DisplayName("ROC-213: 결과의 message는 항상 서버가 정한 문구이고 AI의 message는 들어가지 않는다")
	void aiMessageIsNeverUsed() {
		AiJobError mapped = InsightFailureMapper
			.userError(failed("run-1", error("INSIGHT_VALIDATION_FAILED", "LLM 응답 조각: {\"risk\":null}", Map.of())));

		assertThat(mapped.message()).isEqualTo(INSIGHT_FAILED_MESSAGE).doesNotContain("LLM 응답 조각");
	}

	// ===== details 조립 =====

	@Test
	@DisplayName("ROC-213: NO_DATA는 AI가 attempts를 주지 않으므로 details에 traceId만 있고 attempts는 없다")
	void noDataHasNoAttempts() {
		AiJobError mapped = InsightFailureMapper.userError(failed("run-1", error("NO_DATA", "x", Map.of())));

		assertThat(mapped.details()).containsOnlyKeys("traceId").containsEntry("traceId", "run-1");
	}

	@Test
	@DisplayName("ROC-213: AI가 attempts를 줬을 때만 details.attempts를 싣고, failedAttempts·그 밖의 AI details는 싣지 않는다")
	void attemptsOnlyWhenGiven() {
		Map<String, Object> details = Map.of("attempts", 3, "failedAttempts",
				List.of(Map.of("attempt", 1, "reasons", List.of("schema: risk missing"))), "extra", "x");

		AiJobError mapped = InsightFailureMapper.userError(failed("run-9", error("INSIGHT_VALIDATION_FAILED", "x", details)));

		assertThat(mapped.details()).containsOnlyKeys("traceId", "attempts")
			.containsEntry("traceId", "run-9")
			.containsEntry("attempts", 3);
	}

	@Test
	@DisplayName("ROC-213: attempts가 정수가 아니면(문자열·실수) 싣지 않는다")
	void nonIntegerAttemptsAreDropped() {
		for (Object attempts : List.of("3", 2.5, List.of(3), Map.of("a", 1))) {
			AiJobError mapped = InsightFailureMapper
				.userError(failed("run-1", error("AI_UNAVAILABLE", "x", Map.of("attempts", attempts))));

			assertThat(mapped.details()).as(String.valueOf(attempts)).containsOnlyKeys("traceId");
		}
	}

	@Test
	@DisplayName("ROC-213: 작업의 traceId가 없으면 오류 details의 traceId를 쓴다. 둘 다 없으면 키를 뺀다")
	void traceIdFallsBackToDetails() {
		AiJobError fromDetails = InsightFailureMapper
			.userError(failed(null, error("AI_UNAVAILABLE", "x", Map.of("traceId", "run-d", "attempts", 3))));
		AiJobError none = InsightFailureMapper.userError(failed(null, error("AI_UNAVAILABLE", "x", Map.of())));

		assertThat(fromDetails.details()).containsEntry("traceId", "run-d").containsEntry("attempts", 3);
		assertThat(none.details()).isEmpty();
	}

	@Test
	@DisplayName("ROC-213: 작업의 traceId가 있으면 오류 details의 traceId보다 먼저 쓴다")
	void jobTraceIdWins() {
		AiJobError mapped = InsightFailureMapper
			.userError(failed("run-top", error("AI_UNAVAILABLE", "x", Map.of("traceId", "run-details"))));

		assertThat(mapped.details()).containsEntry("traceId", "run-top");
	}

	@Test
	@DisplayName("ROC-213: 식별자 모양이 아닌 traceId(줄바꿈·공백·한글·너무 김)는 (unrecognized)가 아니라 키를 뺀다")
	void invalidTraceIdIsOmitted() {
		for (String bad : List.of("run-1\nforged", "run 1", "실행-1", "x".repeat(129), "")) {
			AiJobError mapped = InsightFailureMapper.userError(failed(bad, error("NO_DATA", "x", Map.of())));

			assertThat(mapped.details()).as(bad).doesNotContainKey("traceId");
		}
		// 작업의 traceId가 이상하면 오류 details의 값으로 넘어가지 않는다(둘 중 먼저 있는 값 하나만 본다).
		assertThat(InsightFailureMapper
			.userError(failed("bad\nid", error("NO_DATA", "x", Map.of("traceId", "run-details"))))
			.details()).doesNotContainKey("traceId");
	}

	@Test
	@DisplayName("ROC-213: error 없이 FAILED가 와도 traceId만 담은 INSIGHT_FAILED를 만든다")
	void failedWithoutError() {
		AiJobError mapped = InsightFailureMapper.userError(failed("run-1", null));

		assertThat(mapped.code()).isEqualTo("INSIGHT_FAILED");
		assertThat(mapped.details()).containsOnlyKeys("traceId");
	}

}
