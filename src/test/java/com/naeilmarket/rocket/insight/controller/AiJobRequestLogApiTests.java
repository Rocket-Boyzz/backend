package com.naeilmarket.rocket.insight.controller;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MvcResult;

import com.naeilmarket.rocket.common.web.RequestIdFilter;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-118: 하나의 requestId로 backend 로그와 그 AI 작업(jobId·traceId)을 찾을 수 있다(공통 ADR-013·019,
 * docs/adr/2026-11-05-ai-job-request-log.md). 접수 응답 헤더의 requestId로 {@code AI_JOB_ACCEPTED}를 찾아 jobId를 얻고, 그 jobId로 조회 때의
 * {@code AI_JOB_UPDATED}(상태 전이·traceId)를 찾는다. 인사이트 경로로 확인한다(설명 초안·1차 분석은 각 API 테스트).
 */
@ExtendWith(OutputCaptureExtension.class)
class AiJobRequestLogApiTests extends InsightApiTestBase {

	private static final String PERIOD = "{\"from\":\"2026-10-26\",\"to\":\"2026-11-08\"}";

	private static final Pattern JOB_ID_FIELD = Pattern.compile(" jobId=(\\S+)");

	@Test
	@DisplayName("ROC-118: 접수 응답 헤더의 requestId로 AI_JOB_ACCEPTED(INFO)를 찾으면 응답과 같은 jobId가 있고, AI로 간 X-Request-Id도 같은 값이다")
	void acceptedLogLinksRequestIdToJobId(CapturedOutput output) throws Exception {
		Owned owned = ownedProductWithViewers(1);
		String jobId = newJobId();
		aiAccepts(jobId);

		MvcResult result = submit(owned, PERIOD);

		assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(202);
		String requestId = requestId(result);
		assertThat(lastAiPost().header(RequestIdFilter.HEADER)).isEqualTo(requestId);
		List<String> accepted = lines(output, "AI_JOB_ACCEPTED", "requestId=" + requestId);
		assertThat(accepted).hasSize(1);
		assertThat(jobIdOf(accepted.get(0))).isEqualTo(acceptedJobId(result));
		assertThat(accepted.get(0)).contains(" INFO ")
			.contains("AI_JOB_ACCEPTED jobId=" + jobId + " type=insight status=CREATED requestId=" + requestId);
		assertNoCompanyOrProduct(output, owned);
	}

	@Test
	@DisplayName("ROC-118: 조회로 상태가 바뀌거나 traceId를 처음 알면 AI_JOB_UPDATED에 jobId·from·to·traceId와 그 조회의 requestId를 남기고, 그대로면 다시 남기지 않는다")
	void updatedLogOnlyOnChange(CapturedOutput output) throws Exception {
		Owned owned = ownedProductWithViewers(1);
		String jobId = newJobId();
		aiAccepts(jobId);
		assertThat(submit(owned, PERIOD).getResponse().getStatus()).isEqualTo(202);

		aiJobIs(jobId, "RUNNING", ",\"traceId\":\"run-1\"");
		MvcResult running = getJob(owned.token(), jobId);
		MvcResult unchanged = getJob(owned.token(), jobId);
		aiJobIs(jobId, "COMPLETED", ",\"traceId\":\"run-1\",\"result\":{\"insight\":{\"summary\":\"요약 원문\"}}");
		MvcResult completed = getJob(owned.token(), jobId);

		assertThat(text(completed, "$.status")).isEqualTo("COMPLETED");
		List<String> updated = lines(output, "AI_JOB_UPDATED jobId=" + jobId + " ");
		assertThat(updated).hasSize(2);
		assertThat(updated.get(0)).contains(" INFO ")
			.contains("AI_JOB_UPDATED jobId=" + jobId + " type=insight from=CREATED to=RUNNING traceId=run-1 requestId="
					+ requestId(running));
		assertThat(updated.get(1))
			.contains("AI_JOB_UPDATED jobId=" + jobId + " type=insight from=RUNNING to=COMPLETED traceId=run-1 requestId="
					+ requestId(completed));
		assertThat(output.getAll()).doesNotContain("요약 원문");
		assertThat(lines(output, "AI_JOB_UPDATED", "requestId=" + requestId(unchanged))).isEmpty();
		// 조회 요청이 AI로 넘긴 X-Request-Id는 그 조회의 requestId다.
		var gets = this.ai.requests("GET", jobPath(jobId));
		assertThat(gets.get(gets.size() - 1).header(RequestIdFilter.HEADER)).isEqualTo(requestId(completed));
		assertNoCompanyOrProduct(output, owned);
	}

	@Test
	@DisplayName("ROC-118: 같은 기업·상품·기간의 진행 중 작업을 돌려줄 때는 AI_JOB_REUSED에 돌려준 jobId와 이 접수의 requestId를 남기고 ACCEPTED는 다시 남기지 않는다")
	void reusedLogNamesReturnedJob(CapturedOutput output) throws Exception {
		Owned owned = ownedProductWithViewers(1);
		String jobId = newJobId();
		aiAccepts(jobId);
		assertThat(submit(owned, PERIOD).getResponse().getStatus()).isEqualTo(202);
		aiJobIs(jobId, "RUNNING", "");

		MvcResult again = submit(owned, PERIOD);

		assertThat(acceptedJobId(again)).isEqualTo(jobId);
		String requestId = requestId(again);
		assertThat(lines(output, "AI_JOB_REUSED", "requestId=" + requestId)).singleElement()
			.asString()
			.contains(" INFO ")
			.contains("AI_JOB_REUSED jobId=" + jobId + " type=insight status=RUNNING requestId=" + requestId);
		assertThat(lines(output, "AI_JOB_ACCEPTED jobId=" + jobId + " ")).hasSize(1);
		assertNoCompanyOrProduct(output, owned);
	}

	@Test
	@DisplayName("ROC-118: 재접수 전 갱신이 AI 오류로 실패해 보관된 작업을 그대로 돌려줘도 AI_JOB_REUSED를 남기고 UPDATED는 남기지 않는다")
	void reusedLogWhenRefreshFails(CapturedOutput output) throws Exception {
		Owned owned = ownedProductWithViewers(1);
		String jobId = newJobId();
		aiAccepts(jobId);
		assertThat(submit(owned, PERIOD).getResponse().getStatus()).isEqualTo(202);
		this.ai.respond("GET", jobPath(jobId), 503,
				"{\"error\":{\"code\":\"AI_UNAVAILABLE\",\"message\":\"AI 오류 원문\",\"details\":{}}}");

		MvcResult again = submit(owned, PERIOD);

		assertThat(again.getResponse().getStatus()).as(bodyOf(again)).isEqualTo(202);
		assertThat(acceptedJobId(again)).isEqualTo(jobId);
		assertThat(aiGetCount(jobId)).isEqualTo(1);
		String requestId = requestId(again);
		assertThat(lines(output, "AI_JOB_REUSED", "requestId=" + requestId)).singleElement()
			.asString()
			.contains("AI_JOB_REUSED jobId=" + jobId + " type=insight status=CREATED requestId=" + requestId);
		assertThat(lines(output, "AI_JOB_UPDATED jobId=" + jobId + " ")).isEmpty();
		assertThat(output.getAll()).doesNotContain("AI 오류 원문");
	}

	@Test
	@DisplayName("ROC-118: AI가 준 jobId를 보관하지 못하면(경로에 쓸 수 없는 모양·이미 보관 중인 ID) AI_JOB_ACCEPTED를 남기지 않는다")
	void noAcceptedLogWhenStoreRejects(CapturedOutput output) throws Exception {
		Owned first = ownedProductWithViewers(1);
		aiAccepts("bad/job");
		MvcResult badShape = submit(first, PERIOD);
		assertThat(badShape.getResponse().getStatus()).isEqualTo(503);

		String jobId = newJobId();
		aiAccepts(jobId);
		assertThat(submit(first, PERIOD).getResponse().getStatus()).isEqualTo(202);
		Owned second = ownedProductWithViewers(1);
		MvcResult duplicate = submit(second, PERIOD);
		assertThat(duplicate.getResponse().getStatus()).isEqualTo(503);

		assertThat(lines(output, "AI_JOB_ACCEPTED", "requestId=" + requestId(badShape))).isEmpty();
		assertThat(lines(output, "AI_JOB_ACCEPTED", "requestId=" + requestId(duplicate))).isEmpty();
		assertThat(lines(output, "AI_JOB_ACCEPTED jobId=" + jobId + " ")).hasSize(1);
		assertThat(output.getAll()).doesNotContain("AI_JOB_ACCEPTED jobId=bad/job");
	}

	/** AI_JOB_ 로그에는 식별자만 있고 기업 ID·상품 ID·상품명은 없다. */
	private static void assertNoCompanyOrProduct(CapturedOutput output, Owned owned) {
		List<String> jobLines = lines(output, "AI_JOB_");
		assertThat(jobLines).isNotEmpty();
		assertThat(jobLines).allSatisfy((line) -> assertThat(line).doesNotContain(owned.companyId().toString())
			.doesNotContain(owned.product().id().toString())
			.doesNotContain(owned.product().name()));
	}

	private static List<String> lines(CapturedOutput output, String... needles) {
		return output.getAll().lines().filter((line) -> {
			for (String needle : needles) {
				if (!line.contains(needle)) {
					return false;
				}
			}
			return true;
		}).toList();
	}

	private static String jobIdOf(String line) {
		Matcher matcher = JOB_ID_FIELD.matcher(line);
		assertThat(matcher.find()).as(line).isTrue();
		return matcher.group(1);
	}

	private static String requestId(MvcResult result) {
		String requestId = result.getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(requestId).startsWith("req_");
		return requestId;
	}

}
