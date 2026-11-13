package com.naeilmarket.rocket.insight.controller;

import java.time.Duration;
import java.time.Instant;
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

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-203: AI 인사이트 완료 결과를 DB({@code "aiInsight"})에 저장하고 같은 기업·상품·기간은 같은 날(KST, 접수 시각 기준) 안에서 다시
 * 쓴다(공통 ADR-053, docs/adr/2026-11-05-insight-result-reuse.md). PostgreSQL 17과 가짜 AI 서버까지 거쳐 확인한다.
 *
 * <p>
 * 오늘은 2026-11-08 12:00 KST다({@link InsightApiTestBase}). 서버 재시작은 보관소에서 작업을 지워 흉내 낸다.
 */
@ExtendWith(OutputCaptureExtension.class)
class InsightResultReuseApiTests extends InsightApiTestBase {

	private static final String PERIOD = "{\"from\":\"2026-10-26\",\"to\":\"2026-11-08\"}";

	private static final String RESULT = "{\"traceId\":\"run-1\",\"attempts\":1,\"insight\":{\"summary\":\"관심은 있으나 구매가 적습니다.\"}}";

	/** 2026-11-08 23:50 KST. */
	private static final Instant BEFORE_MIDNIGHT = Instant.parse("2026-11-08T14:50:00Z");

	/** 2026-11-09 00:00 KST. */
	private static final Instant MIDNIGHT = Instant.parse("2026-11-08T15:00:00Z");

	@Autowired
	AiJobStore store;

	/** 접수까지 마친 작업 하나. */
	private record Accepted(Owned owned, String jobId) {
	}

	private Accepted accepted() throws Exception {
		Owned owned = ownedProductWithViewers(2);
		String jobId = newJobId();
		aiAccepts(jobId);
		MvcResult result = submit(owned, PERIOD);
		assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(202);
		assertThat(acceptedJobId(result)).isEqualTo(jobId);
		return new Accepted(owned, jobId);
	}

	/** AI가 작업을 끝냈다고 하게 하고 조회해 backend가 완료를 보게 한다. */
	private Accepted completed() throws Exception {
		Accepted job = accepted();
		aiJobIs(job.jobId(), "COMPLETED", ",\"traceId\":\"run-1\",\"result\":" + RESULT);
		assertThat(text(getJob(job.owned().token(), job.jobId()), "$.status")).isEqualTo("COMPLETED");
		return job;
	}

	// ===== 저장 =====

	@Test
	@DisplayName("ROC-203: 작업이 COMPLETED가 된 것을 처음 본 조회가 결과를 한 행 저장한다(기간·traceId·접수 시각·KST 접수일, AI 입력은 저장하지 않음)")
	void completedResultIsStoredOnce() throws Exception {
		Accepted job = completed();
		// 다시 조회해도 행은 늘지 않는다.
		getJob(job.owned().token(), job.jobId());

		List<Map<String, Object>> rows = this.jdbc.queryForList(
				"select \"companyId\", \"productId\", \"fromDate\"::text as \"fromDate\", \"toDate\"::text as \"toDate\", "
						+ "\"traceId\", result::text as result, \"requestedAt\", \"requestedDate\"::text as \"requestedDate\", "
						+ "\"completedAt\" from \"aiInsight\" where \"jobId\" = ?",
				job.jobId());

		assertThat(rows).hasSize(1);
		Map<String, Object> row = rows.get(0);
		assertThat(row.get("companyId")).isEqualTo(job.owned().companyId());
		assertThat(row.get("productId")).isEqualTo(job.owned().product().id());
		assertThat(row.get("fromDate")).isEqualTo("2026-10-26");
		assertThat(row.get("toDate")).isEqualTo("2026-11-08");
		assertThat(row.get("traceId")).isEqualTo("run-1");
		assertThat((Map<String, Object>) JsonPath.read((String) row.get("result"), "$"))
			.isEqualTo(JsonPath.read(RESULT, "$"));
		assertThat(((java.sql.Timestamp) row.get("requestedAt")).toInstant()).isEqualTo(NOW);
		assertThat(row.get("requestedDate")).isEqualTo("2026-11-08");
		assertThat(((java.sql.Timestamp) row.get("completedAt")).toInstant()).isEqualTo(NOW);
		assertThat(this.jdbc.queryForList(
				"select column_name from information_schema.columns where table_name = 'aiInsight'", String.class))
			.containsExactlyInAnyOrder("id", "companyId", "productId", "fromDate", "toDate", "jobId", "traceId",
					"result", "requestedAt", "requestedDate", "completedAt");
	}

	@Test
	@DisplayName("ROC-203: 같은 작업의 COMPLETED를 동시에 조회해도 행은 하나이고 저장 오류가 없다")
	void concurrentPollingStoresOnce(CapturedOutput output) throws Exception {
		Accepted job = accepted();
		this.ai.respondAfter("GET", jobPath(job.jobId()), 200, "{\"jobId\":\"" + job.jobId()
				+ "\",\"type\":\"insight\",\"status\":\"COMPLETED\",\"traceId\":\"run-1\",\"result\":" + RESULT + "}", 300);

		int threads = 4;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Callable<MvcResult>> calls = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				calls.add(() -> getJob(job.owned().token(), job.jobId()));
			}
			for (Future<MvcResult> future : pool.invokeAll(calls)) {
				assertThat(text(future.get(), "$.status")).isEqualTo("COMPLETED");
			}
		}
		finally {
			pool.shutdownNow();
		}

		assertThat(rowCount(job.jobId())).isEqualTo(1);
		// 두 번째 저장이 제약 위반으로 실패해 삼켜진 것이 아니라 아무것도 하지 않았다.
		assertThat(output.getAll()).doesNotContain("AI job progress handler failed");
	}

	@Test
	@DisplayName("ROC-203: 완료됐지만 저장되지 않은(저장 전·저장 실패) 작업도 같은 날 재접수가 메모리에서 다시 쓰고 저장한다(AI를 다시 부르지 않음)")
	void unsavedCompletionIsReusedFromMemoryAndStored() throws Exception {
		Accepted job = completed();
		this.jdbc.update("delete from \"aiInsight\" where \"jobId\" = ?", job.jobId());
		aiAccepts(newJobId());

		MvcResult result = submit(job.owned(), PERIOD);

		assertThat(acceptedJobId(result)).isEqualTo(job.jobId());
		assertThat(text(result, "$.status")).isEqualTo("COMPLETED");
		assertThat(aiPostCount()).isEqualTo(1);
		assertThat(rowCount(job.jobId())).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-203: 오늘 저장된 결과가 있어도 고른 기간에 고유 조회자가 없으면 재사용보다 먼저 422 NO_DATA다(확인 순서)")
	void noDataIsCheckedBeforeReuse() throws Exception {
		Owned owned = ownedProduct();
		String jobId = newJobId();
		this.jdbc.update("insert into \"aiInsight\" (\"companyId\", \"productId\", \"fromDate\", \"toDate\", \"jobId\", "
				+ "result, \"requestedAt\", \"requestedDate\", \"completedAt\") values (?, ?, date '2026-10-26', "
				+ "date '2026-11-08', ?, '{}'::jsonb, now(), date '2026-11-08', now())", owned.companyId(),
				owned.product().id(), jobId);

		MvcResult result = submit(owned, PERIOD);

		assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(422);
		assertThat(errorCode(result)).isEqualTo("NO_DATA");
		assertThat(this.ai.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-203: FAILED로 끝난 작업은 저장하지 않고, 같은 날 재접수는 새 작업을 만든다")
	void failedJobIsNotStored() throws Exception {
		Accepted job = accepted();
		aiJobIs(job.jobId(), "FAILED", ",\"error\":{\"code\":\"AI_UNAVAILABLE\",\"message\":\"실패\",\"details\":{}}");
		assertThat(text(getJob(job.owned().token(), job.jobId()), "$.status")).isEqualTo("FAILED");

		assertThat(rowCount(job.jobId())).isZero();
		String next = newJobId();
		aiAccepts(next);
		assertThat(acceptedJobId(submit(job.owned(), PERIOD))).isEqualTo(next);
	}

	// ===== 같은 날 재사용 =====

	@Test
	@DisplayName("ROC-203: 같은 날 같은 기업·상품·기간을 다시 접수하면 AI를 부르지 않고 저장된 jobId를 202 COMPLETED로 준다")
	void sameDayResubmitReusesStoredResult(CapturedOutput output) throws Exception {
		Accepted job = completed();
		aiAccepts(newJobId());

		MvcResult result = submit(job.owned(), PERIOD);

		assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(202);
		assertThat((Map<String, Object>) JsonPath.read(bodyOf(result), "$")).containsExactlyInAnyOrderEntriesOf(Map.of(
				"jobId", job.jobId(), "type", "insight", "status", "COMPLETED", "statusUrl",
				"/api/v1/ai-jobs/" + job.jobId(), "regenerableAt", MIDNIGHT.toString()));
		assertThat(aiPostCount()).isEqualTo(1);
		assertThat(output.getAll()).contains("AI_JOB_REUSED jobId=" + job.jobId() + " type=insight status=COMPLETED requestId="
				+ result.getResponse().getHeader("X-Request-Id"));
	}

	@Test
	@DisplayName("ROC-203: 조회 없이 AI가 끝낸 작업도 같은 날 재접수 때 갱신해 저장하고 그 결과를 준다(새 작업 없음)")
	void unpolledCompletionIsStoredAndReusedOnResubmit() throws Exception {
		Accepted job = accepted();
		aiJobIs(job.jobId(), "COMPLETED", ",\"traceId\":\"run-1\",\"result\":" + RESULT);
		aiAccepts(newJobId());

		MvcResult result = submit(job.owned(), PERIOD);

		assertThat(acceptedJobId(result)).isEqualTo(job.jobId());
		assertThat(text(result, "$.status")).isEqualTo("COMPLETED");
		assertThat(aiPostCount()).isEqualTo(1);
		assertThat(rowCount(job.jobId())).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-203: 서버 메모리에서 사라져도(재시작) 같은 날 재접수는 DB의 결과를 쓰고, 작업 조회는 DB에서 결과를 준다")
	void reuseAndLookupSurviveMemoryLoss() throws Exception {
		Accepted job = completed();
		this.store.remove(job.jobId());
		int aiGets = aiGetCount(job.jobId());

		MvcResult resubmit = submit(job.owned(), PERIOD);
		MvcResult lookup = getJob(job.owned().token(), job.jobId());

		assertThat(acceptedJobId(resubmit)).isEqualTo(job.jobId());
		assertThat(text(resubmit, "$.status")).isEqualTo("COMPLETED");
		assertThat(aiPostCount()).isEqualTo(1);
		assertThat(lookup.getResponse().getStatus()).as(bodyOf(lookup)).isEqualTo(200);
		assertThat((Map<String, Object>) JsonPath.read(bodyOf(lookup), "$")).containsOnlyKeys("jobId", "type", "status",
				"traceId", "createdAt", "result", "generatedAt", "regenerableAt", "insightId");
		assertThat(text(lookup, "$.type")).isEqualTo("insight");
		assertThat(text(lookup, "$.status")).isEqualTo("COMPLETED");
		assertThat(text(lookup, "$.traceId")).isEqualTo("run-1");
		assertThat(text(lookup, "$.createdAt")).isEqualTo(NOW.toString());
		assertThat((Map<String, Object>) JsonPath.read(bodyOf(lookup), "$.result")).isEqualTo(JsonPath.read(RESULT, "$"));
		assertThat(aiGetCount(job.jobId())).isEqualTo(aiGets);
	}

	@Test
	@DisplayName("ROC-203: 기간이 다르면 다시 쓰지 않고 새 작업을 만든다")
	void differentPeriodIsNotReused() throws Exception {
		Accepted job = completed();
		String next = newJobId();
		aiAccepts(next);

		MvcResult result = submit(job.owned(), "{\"from\":\"2026-10-27\",\"to\":\"2026-11-08\"}");

		assertThat(acceptedJobId(result)).isEqualTo(next);
		assertThat(aiPostCount()).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-203: 다른 기업은 같은 상품을 접수할 수 없고(403) 저장된 작업도 조회할 수 없다(403 FORBIDDEN_COMPANY, 결과 없음)")
	void otherCompanyCannotReuseOrReadStoredResult() throws Exception {
		Accepted job = completed();
		this.store.remove(job.jobId());
		UUID otherCompany = this.data.insertCompany();

		MvcResult submitted = submit(job.owned().product(), token(otherCompany), PERIOD);
		MvcResult lookup = getJob(token(otherCompany), job.jobId());

		assertThat(submitted.getResponse().getStatus()).isEqualTo(403);
		assertThat(errorCode(submitted)).isEqualTo("FORBIDDEN_COMPANY");
		assertThat(lookup.getResponse().getStatus()).isEqualTo(403);
		assertThat(errorCode(lookup)).isEqualTo("FORBIDDEN_COMPANY");
		assertThat(bodyOf(lookup)).doesNotContain("관심은 있으나").doesNotContain("result");
	}

	// ===== 생성 시각·다시 만들 수 있는 시각(ROC-221) =====

	@Test
	@DisplayName("ROC-221: 완료 작업 조회는 생성 시각(backend가 완료를 처음 본 시각)과 다시 만들 수 있는 시각(접수일 다음 KST 자정)을 주고, 메모리에서 사라져도 DB에서 같은 값을 준다")
	void completedJobShowsGeneratedAndRegenerableAt() throws Exception {
		Accepted job = accepted();
		Instant doneAt = NOW.plus(Duration.ofMinutes(5));
		this.clock.fixAt(doneAt);
		aiJobIs(job.jobId(), "COMPLETED", ",\"traceId\":\"run-1\",\"result\":" + RESULT);

		MvcResult first = getJob(job.owned().token(), job.jobId());
		this.clock.fixAt(doneAt.plus(Duration.ofMinutes(30)));
		this.store.remove(job.jobId());
		MvcResult fromDb = getJob(job.owned().token(), job.jobId());

		for (MvcResult result : new MvcResult[] { first, fromDb }) {
			assertThat(text(result, "$.status")).isEqualTo("COMPLETED");
			assertThat(text(result, "$.generatedAt")).isEqualTo(doneAt.toString());
			assertThat(text(result, "$.regenerableAt")).isEqualTo(MIDNIGHT.toString());
		}
	}

	@Test
	@DisplayName("ROC-221: 진행 중 작업 조회와 새로 만든 접수(CREATED)에는 생성 시각·다시 만들 수 있는 시각이 없다")
	void activeJobHasNoGenerationTimes() throws Exception {
		Accepted job = accepted();
		aiJobIs(job.jobId(), "RUNNING", ",\"traceId\":\"run-1\"");

		MvcResult running = getJob(job.owned().token(), job.jobId());

		assertThat((Map<String, Object>) JsonPath.read(bodyOf(running), "$")).doesNotContainKeys("generatedAt",
				"regenerableAt");
		String next = newJobId();
		aiAccepts(next);
		Owned other = ownedProductWithViewers(2);
		MvcResult created = submit(other, PERIOD);
		assertThat(text(created, "$.status")).isEqualTo("CREATED");
		assertThat((Map<String, Object>) JsonPath.read(bodyOf(created), "$")).doesNotContainKeys("generatedAt",
				"regenerableAt");
	}

	@Test
	@DisplayName("ROC-221: 23:50에 접수해 00:10에 끝난 결과는 다시 만들 수 있는 시각이 이미 지난 자정이다(접수일 기준, 재접수는 새 작업)")
	void regenerableAtFollowsSubmissionDate() throws Exception {
		this.clock.fixAt(BEFORE_MIDNIGHT);
		Accepted job = accepted();
		Instant doneAt = MIDNIGHT.plus(Duration.ofMinutes(10));
		this.clock.fixAt(doneAt);
		aiJobIs(job.jobId(), "COMPLETED", ",\"traceId\":\"run-1\",\"result\":" + RESULT);

		MvcResult result = getJob(job.owned().token(), job.jobId());

		assertThat(text(result, "$.generatedAt")).isEqualTo(doneAt.toString());
		assertThat(text(result, "$.regenerableAt")).isEqualTo(MIDNIGHT.toString());
	}

	@Test
	@DisplayName("ROC-221: 다른 종류 작업(1차 분석 등)의 완료 조회에는 두 필드가 없다")
	void otherJobTypesHaveNoGenerationTimes() {
		com.naeilmarket.rocket.ai.job.store.StoredAiJob idea = new com.naeilmarket.rocket.ai.job.store.StoredAiJob(
				"job-1", "idea-analysis", UUID.randomUUID(), com.naeilmarket.rocket.ai.client.AiJobStatus.COMPLETED,
				"run-1", 1, NOW, null, null, NOW);

		com.naeilmarket.rocket.ai.job.dto.AiJobResponse response = com.naeilmarket.rocket.ai.job.dto.AiJobResponse
			.from(idea, null, idea.error());

		assertThat(response.generatedAt()).isNull();
		assertThat(response.regenerableAt()).isNull();
	}

	// ===== 날짜 경계(KST) =====

	@Test
	@DisplayName("ROC-203: KST 자정 직전까지는 다시 쓰고, 자정이 지나면 같은 기간이라도 새로 만든다")
	void nextKstDayCreatesNewJob() throws Exception {
		Accepted job = completed();

		this.clock.fixAt(MIDNIGHT.minusSeconds(1));
		assertThat(acceptedJobId(submit(job.owned(), PERIOD))).isEqualTo(job.jobId());

		this.clock.fixAt(MIDNIGHT);
		String next = newJobId();
		aiAccepts(next);
		MvcResult result = submit(job.owned(), PERIOD);

		assertThat(acceptedJobId(result)).isEqualTo(next);
		assertThat(text(result, "$.status")).isEqualTo("CREATED");
		assertThat(aiPostCount()).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-203: 날짜는 접수 시각 기준이다(23:50 접수·00:10 완료 결과는 전날 결과라 00:10 재접수는 새 작업)")
	void requestedDateFollowsSubmissionTime() throws Exception {
		this.clock.fixAt(BEFORE_MIDNIGHT);
		Accepted job = accepted();

		this.clock.fixAt(MIDNIGHT.plus(Duration.ofMinutes(10)));
		aiJobIs(job.jobId(), "COMPLETED", ",\"traceId\":\"run-1\",\"result\":" + RESULT);
		assertThat(text(getJob(job.owned().token(), job.jobId()), "$.status")).isEqualTo("COMPLETED");
		String next = newJobId();
		aiAccepts(next);
		MvcResult result = submit(job.owned(), PERIOD);

		assertThat(this.jdbc.queryForObject("select \"requestedDate\"::text from \"aiInsight\" where \"jobId\" = ?",
				String.class, job.jobId()))
			.isEqualTo("2026-11-08");
		assertThat(acceptedJobId(result)).isEqualTo(next);
	}

	@Test
	@DisplayName("ROC-203: 메모리 보관 기간(24시간)이 지나도 완료 결과는 DB에서 조회된다")
	void storedResultOutlivesMemoryTtl() throws Exception {
		Accepted job = completed();

		this.clock.fixAt(NOW.plus(Duration.ofHours(25)));
		MvcResult lookup = getJob(job.owned().token(), job.jobId());

		assertThat(lookup.getResponse().getStatus()).as(bodyOf(lookup)).isEqualTo(200);
		assertThat(text(lookup, "$.status")).isEqualTo("COMPLETED");
	}

	private int rowCount(String jobId) {
		return this.jdbc.queryForObject("select count(*) from \"aiInsight\" where \"jobId\" = ?", Integer.class, jobId);
	}

}
