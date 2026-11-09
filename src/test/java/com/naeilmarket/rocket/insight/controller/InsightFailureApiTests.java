package com.naeilmarket.rocket.insight.controller;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-213: 실패한 인사이트 작업의 조회 응답(`GET /ai-jobs/{jobId}`)은 AI의 오류 코드를 사용자용 코드로 바꾸고(NO_DATA만 표본 부족, 나머지는
 * INSIGHT_FAILED), 자세한 원인은 jobId로 찾을 수 있는 내부 로그 한 줄(`AI_JOB_FAILURE_DETAIL`)에만 남긴다. PostgreSQL 17과 가짜 AI 서버를 거친다.
 */
@ExtendWith(OutputCaptureExtension.class)
class InsightFailureApiTests extends InsightApiTestBase {

	private static final String PERIOD = "{\"from\":\"2026-10-26\",\"to\":\"2026-11-08\"}";

	private static final String INSIGHT_FAILED_MESSAGE = "인사이트를 만들지 못했습니다. 잠시 후 다시 시도해 주세요.";

	/** 응답과 로그에 나가면 안 되는 AI 쪽 문장. */
	private static final String LEAK = "LEAK-응답조각-12345";

	private record Accepted(Owned owned, String jobId) {
	}

	private Accepted accepted() throws Exception {
		Owned owned = ownedProductWithViewers(2);
		String jobId = newJobId();
		aiAccepts(jobId);
		MvcResult result = submit(owned, PERIOD);
		assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(202);
		return new Accepted(owned, jobId);
	}

	private void aiFails(String jobId, String code, String detailsJson) {
		aiJobIs(jobId, "FAILED", ",\"traceId\":\"run-9\",\"error\":{\"code\":\"" + code + "\",\"message\":\"" + LEAK
				+ "\",\"details\":" + detailsJson + "}");
	}

	private static String failedAttempts() {
		return "[{\"attempt\":1,\"reasons\":[\"schema: " + LEAK + "\"]},{\"attempt\":2,\"reasons\":[\"llm: Timeout\"]}]";
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> details(MvcResult result) throws Exception {
		return JsonPath.read(bodyOf(result), "$.error.details");
	}

	// ===== 응답: 코드 매핑 =====

	@Test
	@DisplayName("ROC-213: AI의 NO_DATA는 사용자 코드 NO_DATA(접수 거절과 같은 문구)이고 details에 traceId만 있다")
	void noDataIsSampleShortage() throws Exception {
		Accepted job = accepted();
		aiFails(job.jobId(), "NO_DATA", "{}");

		MvcResult result = getJob(job.owned().token(), job.jobId());

		assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(200);
		assertThat(text(result, "$.status")).isEqualTo("FAILED");
		assertThat(text(result, "$.error.code")).isEqualTo("NO_DATA");
		assertThat(text(result, "$.error.message")).isEqualTo("아직 수집된 반응이 없습니다.");
		assertThat(details(result)).containsOnlyKeys("traceId").containsEntry("traceId", "run-9");
		assertThat(bodyOf(result)).doesNotContain(LEAK).doesNotContain("failedAttempts");
	}

	@Test
	@DisplayName("ROC-213: AI의 INSIGHT_VALIDATION_FAILED는 INSIGHT_FAILED이고 details는 traceId·attempts뿐이다")
	void validationFailureIsInsightFailed() throws Exception {
		Accepted job = accepted();
		aiFails(job.jobId(), "INSIGHT_VALIDATION_FAILED", "{\"attempts\":3,\"failedAttempts\":" + failedAttempts() + "}");

		MvcResult result = getJob(job.owned().token(), job.jobId());

		assertThat(text(result, "$.error.code")).isEqualTo("INSIGHT_FAILED");
		assertThat(text(result, "$.error.message")).isEqualTo(INSIGHT_FAILED_MESSAGE);
		assertThat(details(result)).containsExactlyInAnyOrderEntriesOf(Map.of("traceId", "run-9", "attempts", 3));
		assertThat(bodyOf(result)).doesNotContain(LEAK).doesNotContain("failedAttempts").doesNotContain("Timeout");
	}

	@Test
	@DisplayName("ROC-213: AI의 AI_UNAVAILABLE(LLM 일시 오류·설정 오류)은 INSIGHT_FAILED이고 failedAttempts는 응답에 없다")
	void aiUnavailableIsInsightFailed() throws Exception {
		Accepted job = accepted();
		aiFails(job.jobId(), "AI_UNAVAILABLE", "{\"attempts\":3,\"failedAttempts\":" + failedAttempts() + "}");

		MvcResult result = getJob(job.owned().token(), job.jobId());

		assertThat(text(result, "$.error.code")).isEqualTo("INSIGHT_FAILED");
		assertThat(text(result, "$.error.message")).isEqualTo(INSIGHT_FAILED_MESSAGE);
		assertThat(details(result)).containsExactlyInAnyOrderEntriesOf(Map.of("traceId", "run-9", "attempts", 3));
		assertThat(bodyOf(result)).doesNotContain(LEAK).doesNotContain("failedAttempts");
	}

	@Test
	@DisplayName("ROC-213: AI의 INTERNAL_ERROR(details 비어 있음)는 INSIGHT_FAILED이고 attempts 키가 없다")
	void internalErrorIsInsightFailed() throws Exception {
		Accepted job = accepted();
		aiFails(job.jobId(), "INTERNAL_ERROR", "{}");

		MvcResult result = getJob(job.owned().token(), job.jobId());

		assertThat(text(result, "$.error.code")).isEqualTo("INSIGHT_FAILED");
		assertThat(text(result, "$.error.message")).isEqualTo(INSIGHT_FAILED_MESSAGE);
		assertThat(details(result)).containsOnlyKeys("traceId");
		assertThat(bodyOf(result)).doesNotContain(LEAK);
	}

	@Test
	@DisplayName("ROC-213: 모르는 AI 코드나 code 없는 오류, error 없는 FAILED도 INSIGHT_FAILED다")
	void unknownCodeAndMissingErrorAreInsightFailed() throws Exception {
		Accepted unknown = accepted();
		aiFails(unknown.jobId(), "BRAND_NEW_CODE", "{}");
		Accepted noCode = accepted();
		aiJobIs(noCode.jobId(), "FAILED", ",\"error\":{\"message\":\"" + LEAK + "\",\"details\":{}}");
		Accepted noError = accepted();
		aiJobIs(noError.jobId(), "FAILED", ",\"traceId\":\"run-3\"");

		for (Accepted job : List.of(unknown, noCode, noError)) {
			MvcResult result = getJob(job.owned().token(), job.jobId());

			assertThat(result.getResponse().getStatus()).isEqualTo(200);
			assertThat(text(result, "$.error.code")).as(job.jobId()).isEqualTo("INSIGHT_FAILED");
			assertThat(text(result, "$.error.message")).isEqualTo(INSIGHT_FAILED_MESSAGE);
			assertThat(bodyOf(result)).doesNotContain(LEAK);
		}
	}

	@Test
	@DisplayName("ROC-213: 응답의 traceId·attempts는 식별자·정수일 때만 담고, 모양이 이상하면 키를 뺀다")
	void oddDetailsAreOmitted() throws Exception {
		Accepted job = accepted();
		aiJobIs(job.jobId(), "FAILED", ",\"error\":{\"code\":\"AI_UNAVAILABLE\",\"message\":\"x\","
				+ "\"details\":{\"traceId\":\"bad id\\nforged\",\"attempts\":\"3\"}}");

		MvcResult result = getJob(job.owned().token(), job.jobId());

		assertThat(text(result, "$.error.code")).isEqualTo("INSIGHT_FAILED");
		assertThat(details(result)).isEmpty();
	}

	@Test
	@DisplayName("ROC-213: 끝난 작업을 다시 조회해도 같은 사용자용 오류를 주고 AI를 다시 부르지 않는다")
	void secondPollGivesSameError() throws Exception {
		Accepted job = accepted();
		aiFails(job.jobId(), "NO_DATA", "{}");

		MvcResult first = getJob(job.owned().token(), job.jobId());
		MvcResult second = getJob(job.owned().token(), job.jobId());

		assertThat(bodyOf(second)).isEqualTo(bodyOf(first));
		assertThat(aiGetCount(job.jobId())).isEqualTo(1);
	}

	// ===== 로그: 실패 원인 =====

	@Test
	@DisplayName("ROC-213: FAILED를 처음 본 순간 jobId·사용자 코드·사유 종류를 담은 AI_JOB_FAILURE_DETAIL 한 줄을 한 번만 남기고 AI 문장은 남기지 않는다")
	void failureDetailIsLoggedOnceByJobId(CapturedOutput output) throws Exception {
		Accepted job = accepted();
		aiFails(job.jobId(), "INSIGHT_VALIDATION_FAILED", "{\"attempts\":3,\"failedAttempts\":" + failedAttempts() + "}");

		MvcResult first = getJob(job.owned().token(), job.jobId());
		getJob(job.owned().token(), job.jobId());

		String all = output.getAll();
		List<String> lines = all.lines().filter((line) -> line.contains("AI_JOB_FAILURE_DETAIL")).toList();
		assertThat(lines).hasSize(1);
		assertThat(lines.get(0)).contains("jobId=" + job.jobId())
			.contains("type=insight")
			.contains("traceId=run-9")
			.contains("aiCode=INSIGHT_VALIDATION_FAILED")
			.contains("userCode=INSIGHT_FAILED")
			.contains("reasons=1:schema,2:llm:Timeout")
			.contains("requestId=" + first.getResponse().getHeader("X-Request-Id"));
		assertThat(all).doesNotContain(LEAK);
		// 운영자 알림 한 줄은 그대로 한 번이다.
		assertThat(all.lines().filter((line) -> line.contains("AI_JOB_FAILED jobId=" + job.jobId())).count()).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-213: 조회 없이 재접수의 갱신이 FAILED를 처음 보면 그 요청의 requestId로 원인 로그를 한 번 남기고, 이후 조회에서는 다시 남기지 않는다")
	void failureFirstSeenOnResubmitIsLoggedOnce(CapturedOutput output) throws Exception {
		Accepted first = accepted();
		aiFails(first.jobId(), "AI_UNAVAILABLE", "{\"attempts\":3,\"failedAttempts\":" + failedAttempts() + "}");
		String second = newJobId();
		aiAccepts(second);

		MvcResult resubmit = submit(first.owned(), PERIOD);
		getJob(first.owned().token(), first.jobId());
		getJob(first.owned().token(), first.jobId());

		assertThat(acceptedJobId(resubmit)).isEqualTo(second);
		List<String> lines = output.getAll()
			.lines()
			.filter((line) -> line.contains("AI_JOB_FAILURE_DETAIL jobId=" + first.jobId()))
			.toList();
		assertThat(lines).singleElement().satisfies((line) -> assertThat(line).contains("userCode=INSIGHT_FAILED")
			.contains("reasons=1:schema,2:llm:Timeout")
			.contains("requestId=" + resubmit.getResponse().getHeader("X-Request-Id")));
		assertThat(output.getAll()).doesNotContain(LEAK);
	}

	@Test
	@DisplayName("ROC-213: NO_DATA 실패의 로그 줄은 사용자 코드 NO_DATA와 reasons=none이다")
	void noDataFailureDetailLine(CapturedOutput output) throws Exception {
		Accepted job = accepted();
		aiFails(job.jobId(), "NO_DATA", "{}");

		getJob(job.owned().token(), job.jobId());

		String line = output.getAll()
			.lines()
			.filter((candidate) -> candidate.contains("AI_JOB_FAILURE_DETAIL jobId=" + job.jobId()))
			.findFirst()
			.orElseThrow();
		assertThat(line).contains("aiCode=NO_DATA").contains("userCode=NO_DATA").contains("reasons=none");
		assertThat(output.getAll()).doesNotContain(LEAK);
	}

	@Test
	@DisplayName("ROC-213: 사유에 줄바꿈 등 이상한 값이 있어도 로그에 가짜 줄이 생기지 않는다")
	void forgedLogLinesAreNotPossible(CapturedOutput output) throws Exception {
		Accepted job = accepted();
		aiJobIs(job.jobId(), "FAILED", ",\"error\":{\"code\":\"AI_UNAVAILABLE\",\"message\":\"x\","
				+ "\"details\":{\"attempts\":3,\"failedAttempts\":[{\"attempt\":1,\"reasons\":[\"llm\\nAI_JOB_FORGED jobId=evil: x\"]}]}}");

		MvcResult result = getJob(job.owned().token(), job.jobId());

		assertThat(text(result, "$.error.code")).isEqualTo("INSIGHT_FAILED");
		assertThat(output.getAll().lines().filter((line) -> line.startsWith("AI_JOB_FORGED"))).isEmpty();
		String line = output.getAll()
			.lines()
			.filter((candidate) -> candidate.contains("AI_JOB_FAILURE_DETAIL jobId=" + job.jobId()))
			.findFirst()
			.orElseThrow();
		assertThat(line).contains("reasons=1:other").doesNotContain("evil");
	}

}
