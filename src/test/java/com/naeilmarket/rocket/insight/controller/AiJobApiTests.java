package com.naeilmarket.rocket.insight.controller;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.support.FakeAiServer.RecordedRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * ROC-186 {@code GET /ai-jobs/{jobId}}(API 명세서 §12, 공통 ADR-043)를 접수 API와 함께 PostgreSQL 17과 가짜 AI 서버까지 거쳐 확인한다.
 * 갱신은 조회할 때만 한다(진행 중인 작업만 AI를 부르고, 끝난 작업은 메모리 값을 준다).
 */
@ExtendWith(OutputCaptureExtension.class)
class AiJobApiTests extends InsightApiTestBase {

	private static final String PERIOD = "{\"from\":\"2026-10-26\",\"to\":\"2026-11-08\"}";

	private static final String RESULT = "{\"traceId\":\"run-1\",\"attempts\":1,\"insight\":{\"summary\":\"관심은 있으나 구매가 적습니다.\"}}";

	/** 접수까지 마친 작업 하나. */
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

	// ===== 조회와 갱신 =====

	@Test
	@DisplayName("ROC-186: 진행 중 작업은 AI에 물어 상태·traceId를 갱신해 주고, 결과·오류 필드는 내지 않는다")
	void runningJobIsRefreshedFromAi() throws Exception {
		Accepted job = accepted();
		aiJobIs(job.jobId(), "RUNNING", ",\"traceId\":\"run-1\"");

		MvcResult result = getJob(job.owned().token(), job.jobId());

		assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(200);
		assertThat((Map<String, Object>) JsonPath.read(bodyOf(result), "$")).containsOnlyKeys("jobId", "type", "status",
				"traceId", "createdAt");
		assertThat(text(result, "$.jobId")).isEqualTo(job.jobId());
		assertThat(text(result, "$.type")).isEqualTo("insight");
		assertThat(text(result, "$.status")).isEqualTo("RUNNING");
		assertThat(text(result, "$.traceId")).isEqualTo("run-1");
		assertThat(text(result, "$.createdAt")).isEqualTo(NOW.toString());
		assertThat(aiGetCount(job.jobId())).isEqualTo(1);
		assertThat(lastAiGet(job.jobId()).header("X-Request-Id")).isEqualTo(result.getResponse().getHeader("X-Request-Id"));
	}

	@Test
	@DisplayName("ROC-186: 접수 직후에도 AI가 아직 모르는 값(traceId)이 없으면 그 필드는 내지 않고 상태는 CREATED다")
	void createdJobWithoutTraceId() throws Exception {
		Accepted job = accepted();
		aiJobIs(job.jobId(), "CREATED", "");

		MvcResult result = getJob(job.owned().token(), job.jobId());

		assertThat(text(result, "$.status")).isEqualTo("CREATED");
		assertThat((Map<String, Object>) JsonPath.read(bodyOf(result), "$")).containsOnlyKeys("jobId", "type", "status",
				"createdAt");
	}

	@Test
	@DisplayName("ROC-186: RUNNING이던 작업이 COMPLETED가 되면 result를 AI가 준 JSON 그대로 담고, 이후에는 AI를 다시 부르지 않는다")
	void completedJobIsServedFromMemory() throws Exception {
		Accepted job = accepted();
		aiJobIs(job.jobId(), "RUNNING", ",\"traceId\":\"run-1\"");
		assertThat(text(getJob(job.owned().token(), job.jobId()), "$.status")).isEqualTo("RUNNING");

		aiJobIs(job.jobId(), "COMPLETED", ",\"traceId\":\"run-1\",\"result\":" + RESULT);
		MvcResult completed = getJob(job.owned().token(), job.jobId());

		assertThat(text(completed, "$.status")).isEqualTo("COMPLETED");
		assertThat((Map<String, Object>) JsonPath.read(bodyOf(completed), "$.result"))
			.isEqualTo(JsonPath.read(RESULT, "$"));
		assertThat((Map<String, Object>) JsonPath.read(bodyOf(completed), "$")).doesNotContainKey("error");
		int callsAfterCompletion = aiGetCount(job.jobId());
		assertThat(callsAfterCompletion).isEqualTo(2);

		// AI가 다른 값을 주더라도 끝난 작업은 메모리 값을 준다.
		aiJobIs(job.jobId(), "RUNNING", "");
		MvcResult again = getJob(job.owned().token(), job.jobId());

		assertThat(text(again, "$.status")).isEqualTo("COMPLETED");
		assertThat((Map<String, Object>) JsonPath.read(bodyOf(again), "$.result"))
			.isEqualTo(JsonPath.read(RESULT, "$"));
		assertThat(aiGetCount(job.jobId())).isEqualTo(callsAfterCompletion);
	}

	@Test
	@DisplayName("ROC-186·213: FAILED 인사이트는 error { code, message, details }를 담되 사용자용 코드·고정 문구이고 result는 내지 않는다(자세한 매핑은 InsightFailureApiTests)")
	void failedJobCarriesError() throws Exception {
		Accepted job = accepted();
		aiJobIs(job.jobId(), "FAILED", ",\"traceId\":\"run-9\",\"error\":{\"code\":\"INSIGHT_VALIDATION_FAILED\","
				+ "\"message\":\"출력 검증에 3번 모두 실패했습니다.\",\"details\":{\"traceId\":\"run-9\",\"attempts\":3}}");

		MvcResult result = getJob(job.owned().token(), job.jobId());

		assertThat(result.getResponse().getStatus()).isEqualTo(200);
		assertThat(text(result, "$.status")).isEqualTo("FAILED");
		assertThat(text(result, "$.error.code")).isEqualTo("INSIGHT_FAILED");
		assertThat(text(result, "$.error.message")).isEqualTo("인사이트를 만들지 못했습니다. 잠시 후 다시 시도해 주세요.");
		assertThat((Map<String, Object>) JsonPath.read(bodyOf(result), "$.error.details"))
			.containsExactlyInAnyOrderEntriesOf(Map.of("traceId", "run-9", "attempts", 3));
		assertThat((Map<String, Object>) JsonPath.read(bodyOf(result), "$")).doesNotContainKey("result");
		assertThat(text(result, "$.traceId")).isEqualTo("run-9");
	}

	// ===== 끝난 뒤 재접수 =====

	@Test
	@DisplayName("ROC-186·203: FAILED로 끝난 뒤 같은 기업·상품·기간을 접수하면 새 작업을 만들고, COMPLETED로 끝난 뒤 같은 날 접수하면 그 작업을 준다(ADR-053)")
	void submitAfterFinish() throws Exception {
		Accepted first = accepted();
		aiJobIs(first.jobId(), "FAILED", ",\"error\":{\"code\":\"AI_UNAVAILABLE\",\"message\":\"실패\",\"details\":{}}");
		assertThat(text(getJob(first.owned().token(), first.jobId()), "$.status")).isEqualTo("FAILED");

		String second = newJobId();
		aiAccepts(second);
		assertThat(acceptedJobId(submit(first.owned(), PERIOD))).isEqualTo(second);
		aiJobIs(second, "COMPLETED", ",\"traceId\":\"run-1\",\"result\":" + RESULT);
		assertThat(text(getJob(first.owned().token(), second), "$.status")).isEqualTo("COMPLETED");

		aiAccepts(newJobId());
		assertThat(acceptedJobId(submit(first.owned(), PERIOD))).isEqualTo(second);
		assertThat(aiPostCount()).isEqualTo(2);
		// 첫 작업의 결과는 아직 조회된다.
		assertThat(text(getJob(first.owned().token(), first.jobId()), "$.status")).isEqualTo("FAILED");
	}

	// ===== 운영자 알림 로그 =====

	@Test
	@DisplayName("ROC-186: FAILED를 처음 본 순간 한 번만 ERROR 로그(jobId·traceId·type·code·attempts·시각·requestId)를 남기고 개인·기업·상품 값은 남기지 않는다")
	void failureIsLoggedOnceWithoutPersonalData(CapturedOutput output) throws Exception {
		Accepted job = accepted();
		aiJobIs(job.jobId(), "FAILED", ",\"traceId\":\"run-9\",\"error\":{\"code\":\"INSIGHT_VALIDATION_FAILED\","
				+ "\"message\":\"출력 검증에 3번 모두 실패했습니다.\",\"details\":{\"traceId\":\"run-9\",\"attempts\":3}}");

		MvcResult first = getJob(job.owned().token(), job.jobId());
		MvcResult second = getJob(job.owned().token(), job.jobId());

		assertThat(first.getResponse().getStatus()).isEqualTo(200);
		assertThat(second.getResponse().getStatus()).isEqualTo(200);
		String all = output.getAll();
		assertThat(count(all, "AI_JOB_FAILED")).isEqualTo(1);
		String line = all.lines().filter((candidate) -> candidate.contains("AI_JOB_FAILED")).findFirst().orElseThrow();
		assertThat(line).contains("ERROR")
			.contains("jobId=" + job.jobId())
			.contains("traceId=run-9")
			.contains("type=insight")
			.contains("code=INSIGHT_VALIDATION_FAILED")
			.contains("attempts=3")
			.contains("occurredAt=" + NOW)
			.contains("requestId=" + first.getResponse().getHeader("X-Request-Id"));
		assertThat(line).doesNotContain(job.owned().companyId().toString())
			.doesNotContain(job.owned().product().id().toString())
			.doesNotContain(job.owned().product().name())
			.doesNotContain("출력 검증");
		// 끝난 작업이라 두 번째 조회는 AI를 부르지 않는다.
		assertThat(aiGetCount(job.jobId())).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-186: 같은 작업의 FAILED를 동시에 조회해도 알림 로그는 한 번이다")
	void failureIsLoggedOnceUnderConcurrentPolling(CapturedOutput output) throws Exception {
		Accepted job = accepted();
		this.ai.respondAfter("GET", jobPath(job.jobId()), 200, "{\"jobId\":\"" + job.jobId()
				+ "\",\"type\":\"insight\",\"status\":\"FAILED\",\"traceId\":\"run-7\",\"error\":{\"code\":\"AI_UNAVAILABLE\",\"message\":\"실패\",\"details\":{\"attempts\":3}}}",
				300);

		int threads = 4;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Callable<MvcResult>> calls = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				calls.add(() -> getJob(job.owned().token(), job.jobId()));
			}
			for (Future<MvcResult> future : pool.invokeAll(calls)) {
				MvcResult result = future.get();
				assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(200);
				assertThat(text(result, "$.status")).isEqualTo("FAILED");
			}
		}
		finally {
			pool.shutdownNow();
		}

		assertThat(count(output.getAll(), "AI_JOB_FAILED")).isEqualTo(1);
		// ROC-213: 원인 로그도 작업당 한 번이다.
		assertThat(count(output.getAll(), "AI_JOB_FAILURE_DETAIL jobId=" + job.jobId())).isEqualTo(1);
	}

	// ===== 소유 확인·없는 작업 =====

	@Test
	@DisplayName("ROC-186: 다른 기업의 작업은 403 FORBIDDEN_COMPANY이고 AI를 부르지 않으며 결과를 싣지 않는다")
	void otherCompanyJobIsForbidden() throws Exception {
		Accepted job = accepted();
		aiJobIs(job.jobId(), "COMPLETED", ",\"result\":" + RESULT);
		UUID otherCompany = this.data.insertCompany();

		MvcResult result = getJob(token(otherCompany), job.jobId());

		assertThat(result.getResponse().getStatus()).isEqualTo(403);
		assertThat(errorCode(result)).isEqualTo("FORBIDDEN_COMPANY");
		assertThat(bodyOf(result)).doesNotContain("관심은 있으나").doesNotContain("result");
		assertThat(aiGetCount(job.jobId())).isZero();
	}

	@Test
	@DisplayName("ROC-186: 없는 작업 ID는 404 JOB_NOT_FOUND이고 AI를 부르지 않는다(경로에 쓸 수 없는 긴 ID도 같다)")
	void unknownJobIsNotFound() throws Exception {
		UUID company = this.data.insertCompany();

		MvcResult missing = getJob(token(company), "no-such-job");
		assertThat(missing.getResponse().getStatus()).isEqualTo(404);
		assertThat(errorCode(missing)).isEqualTo("JOB_NOT_FOUND");

		MvcResult tooLong = getJob(token(company), "x".repeat(70));
		assertThat(tooLong.getResponse().getStatus()).isEqualTo(404);
		assertThat(errorCode(tooLong)).isEqualTo("JOB_NOT_FOUND");
		assertThat(this.ai.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-186: 소비자 계정은 403 FORBIDDEN, 토큰이 없으면 401이다")
	void rejectsOtherRolesAndAnonymous() throws Exception {
		Accepted job = accepted();

		String consumerToken = this.tokens.issueAccessToken(this.data.insertConsumer(), AccountRole.CONSUMER);
		MvcResult consumer = getJob(consumerToken, job.jobId());
		assertThat(consumer.getResponse().getStatus()).isEqualTo(403);
		assertThat(errorCode(consumer)).isEqualTo("FORBIDDEN");

		MvcResult anonymous = this.mvc.perform(get("/api/v1/ai-jobs/" + job.jobId())).andReturn();
		assertThat(anonymous.getResponse().getStatus()).isEqualTo(401);
		assertThat(aiGetCount(job.jobId())).isZero();
	}

	// ===== 보관 기간(TTL 24시간) =====

	@Test
	@DisplayName("ROC-186: 접수한 지 24시간이 지나면 404 JOB_NOT_FOUND이고 AI를 부르지 않는다(24시간 직전까지는 조회된다)")
	void jobExpiresAfterTtl() throws Exception {
		Accepted job = accepted();
		aiJobIs(job.jobId(), "RUNNING", "");

		this.clock.fixAt(NOW.plus(Duration.ofHours(24)).minusSeconds(1));
		assertThat(getJob(job.owned().token(), job.jobId()).getResponse().getStatus()).isEqualTo(200);
		int calls = aiGetCount(job.jobId());

		this.clock.fixAt(NOW.plus(Duration.ofHours(24)));
		MvcResult expired = getJob(job.owned().token(), job.jobId());

		assertThat(expired.getResponse().getStatus()).isEqualTo(404);
		assertThat(errorCode(expired)).isEqualTo("JOB_NOT_FOUND");
		assertThat(aiGetCount(job.jobId())).isEqualTo(calls);

		// 보관 기간이 지난 작업은 중복으로 보지 않는다.
		String next = newJobId();
		aiAccepts(next);
		assertThat(acceptedJobId(submit(job.owned(), PERIOD))).isEqualTo(next);
	}

	// ===== AI 쪽 오류 =====

	@Test
	@DisplayName("ROC-186: AI가 작업을 모른다고(404 JOB_NOT_FOUND) 하면 같은 404를 주고 작업을 지워, 다시 접수하면 새 작업이 생긴다")
	void aiLostJobIsNotFoundAndDropped() throws Exception {
		Accepted job = accepted();
		this.ai.respond("GET", jobPath(job.jobId()), 404,
				"{\"error\":{\"code\":\"JOB_NOT_FOUND\",\"message\":\"작업이 없습니다.\",\"details\":{}}}");

		MvcResult result = getJob(job.owned().token(), job.jobId());
		assertThat(result.getResponse().getStatus()).isEqualTo(404);
		assertThat(errorCode(result)).isEqualTo("JOB_NOT_FOUND");

		// 메모리에서도 지워졌다: 다시 조회해도 AI를 부르지 않고, 같은 기간 접수는 새 작업이다.
		int calls = aiGetCount(job.jobId());
		assertThat(getJob(job.owned().token(), job.jobId()).getResponse().getStatus()).isEqualTo(404);
		assertThat(aiGetCount(job.jobId())).isEqualTo(calls);
		String next = newJobId();
		aiAccepts(next);
		assertThat(acceptedJobId(submit(job.owned(), PERIOD))).isEqualTo(next);
	}

	@Test
	@DisplayName("ROC-186: AI 조회가 실패(503·504)하면 그 오류를 전달하고 작업은 그대로 둬 다음 조회에서 갱신된다")
	void aiFailureOnRefreshKeepsJob() throws Exception {
		Accepted job = accepted();
		this.ai.respond("GET", jobPath(job.jobId()), 500, "not json");

		MvcResult failed = getJob(job.owned().token(), job.jobId());
		assertThat(failed.getResponse().getStatus()).isEqualTo(503);
		assertThat(errorCode(failed)).isEqualTo("AI_UNAVAILABLE");

		aiJobIs(job.jobId(), "COMPLETED", ",\"result\":" + RESULT);
		MvcResult recovered = getJob(job.owned().token(), job.jobId());
		assertThat(recovered.getResponse().getStatus()).isEqualTo(200);
		assertThat(text(recovered, "$.status")).isEqualTo("COMPLETED");
	}

	private RecordedRequest lastAiGet(String jobId) {
		var gets = this.ai.requests("GET", jobPath(jobId));
		return gets.get(gets.size() - 1);
	}

	private static int count(String text, String needle) {
		int count = 0;
		for (int index = text.indexOf(needle); index >= 0; index = text.indexOf(needle, index + needle.length())) {
			count++;
		}
		return count;
	}

}
