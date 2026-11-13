package com.naeilmarket.rocket.insight.controller;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * ROC-186 {@code POST /company/products/{productId}/insights}(API 명세서 §11, 공통 ADR-040·043)을 PostgreSQL 17과 가짜 AI 서버까지
 * 거쳐 확인한다. 작업 조회는 {@link AiJobApiTests}가 본다.
 */
@ExtendWith(OutputCaptureExtension.class)
class InsightSubmitApiTests extends InsightApiTestBase {

	private static final String PERIOD = "{\"from\":\"2026-10-26\",\"to\":\"2026-11-08\"}";

	private static final Instant HIDDEN_AT = Instant.parse("2026-11-01T03:00:00Z");

	// ===== 접수 성공 =====

	@Test
	@DisplayName("ROC-186: 자사 상품 접수는 202 { jobId, type, status, statusUrl }이고 AI의 jobId를 그대로 쓴다")
	void acceptsOwnProduct() throws Exception {
		Owned owned = ownedProductWithViewers(2);
		String jobId = newJobId();
		aiAccepts(jobId);

		MvcResult result = submit(owned, PERIOD);

		assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(202);
		assertThat((Map<String, Object>) JsonPath.read(bodyOf(result), "$")).containsExactlyInAnyOrderEntriesOf(
				Map.of("jobId", jobId, "type", "insight", "status", "CREATED", "statusUrl", "/api/v1/ai-jobs/" + jobId));
	}

	@Test
	@DisplayName("ROC-186·187: AI에는 { productId, from, to, unit: week, input }만 보내고(기업·소비자 값 없음, input은 InsightInputApiTests가 봄) X-Request-Id는 응답 헤더의 requestId와 같다")
	void sendsOnlyProductPeriodWeekUnitAndInputWithRequestId() throws Exception {
		Owned owned = ownedProductWithViewers(1);
		aiAccepts(newJobId());

		MvcResult result = submit(owned, "{\"from\":\"2026-10-27\",\"to\":\"2026-11-02\"}");

		assertThat(result.getResponse().getStatus()).isEqualTo(202);
		var sent = lastAiPost();
		assertThat((Map<String, Object>) JsonPath.read(sent.body(), "$")).containsOnlyKeys("productId", "from", "to",
				"unit", "input");
		assertThat((String) JsonPath.read(sent.body(), "$.productId")).isEqualTo(owned.product().id().toString());
		assertThat((String) JsonPath.read(sent.body(), "$.from")).isEqualTo("2026-10-27");
		assertThat((String) JsonPath.read(sent.body(), "$.to")).isEqualTo("2026-11-02");
		assertThat((String) JsonPath.read(sent.body(), "$.unit")).isEqualTo("week");
		assertThat(sent.header("X-Request-Id")).startsWith("req_")
			.isEqualTo(result.getResponse().getHeader("X-Request-Id"));
		assertThat(sent.body()).doesNotContain(owned.companyId().toString());
	}

	@Test
	@DisplayName("ROC-186: 본문이 없거나 from·to를 생략하면 운영 기간(진열일 ~ 오늘)으로 채우고, 앞뒤 공백은 지운다")
	void normalizesPeriodLikeDashboard() throws Exception {
		Owned owned = ownedProductWithViewers(1);
		aiAccepts(newJobId());

		assertThat(submit(owned, null).getResponse().getStatus()).isEqualTo(202);
		assertThat((String) JsonPath.read(lastAiPost().body(), "$.from")).isEqualTo("2026-10-26");
		assertThat((String) JsonPath.read(lastAiPost().body(), "$.to")).isEqualTo("2026-11-08");

		Owned other = ownedProductWithViewers(1);
		aiAccepts(newJobId());
		assertThat(submit(other, "{\"from\":\" 2026-10-27 \"}").getResponse().getStatus()).isEqualTo(202);
		assertThat((String) JsonPath.read(lastAiPost().body(), "$.from")).isEqualTo("2026-10-27");
		assertThat((String) JsonPath.read(lastAiPost().body(), "$.to")).isEqualTo("2026-11-08");
	}

	@Test
	@DisplayName("ROC-186: 소표본(고유 조회자 1명)도 거절하지 않고 접수한다(ADR-039)")
	void acceptsSmallSample() throws Exception {
		Owned owned = ownedProductWithViewers(1);
		aiAccepts(newJobId());

		assertThat(submit(owned, PERIOD).getResponse().getStatus()).isEqualTo(202);
	}

	@Test
	@DisplayName("ROC-186: 내린(hidden) 상품도 소유 기업은 접수할 수 있다")
	void acceptsHiddenProductOfOwner() throws Exception {
		Owned owned = ownedProductWithViewers(1);
		this.data.hide(owned.product(), HIDDEN_AT);
		aiAccepts(newJobId());

		MvcResult result = submit(owned, "{\"from\":\"2026-10-26\",\"to\":\"2026-11-01\"}");

		assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(202);
	}

	// ===== 권한·확인 순서 =====

	@Test
	@DisplayName("ROC-186: 다른 기업 상품은 403 FORBIDDEN_COMPANY이고 AI를 부르지 않으며 응답에 상품 값이 없다")
	void rejectsOtherCompanyProductWithoutCallingAi() throws Exception {
		Owned owner = ownedProductWithViewers(2);
		UUID otherCompany = this.data.insertCompany();

		MvcResult result = submit(owner.product(), token(otherCompany), PERIOD);

		assertThat(result.getResponse().getStatus()).isEqualTo(403);
		assertThat(errorCode(result)).isEqualTo("FORBIDDEN_COMPANY");
		assertThat(bodyOf(result)).doesNotContain(owner.product().id().toString())
			.doesNotContain(owner.product().name());
		assertThat(this.ai.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-186: 기업과 연결되지 않은 기존 상품도 403 FORBIDDEN_COMPANY다")
	void rejectsExistingProduct() throws Exception {
		TestProduct existing = this.data.insertExistingProduct();
		UUID company = this.data.insertCompany();

		MvcResult result = submit(existing, token(company), PERIOD);

		assertThat(result.getResponse().getStatus()).isEqualTo(403);
		assertThat(errorCode(result)).isEqualTo("FORBIDDEN_COMPANY");
		assertThat(this.ai.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-186: 없는 상품은 404 PRODUCT_NOT_FOUND다")
	void rejectsUnknownProduct() throws Exception {
		UUID company = this.data.insertCompany();
		MvcResult result = this.mvc
			.perform(post("/api/v1/company/products/" + UUID.randomUUID() + "/insights")
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + token(company))
				.contentType("application/json")
				.content(PERIOD))
			.andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(404);
		assertThat(errorCode(result)).isEqualTo("PRODUCT_NOT_FOUND");
	}

	@Test
	@DisplayName("ROC-186: 소유 확인이 입력 검증보다 먼저다 - 남의 상품에는 잘못된 기간을 보내도 403이다")
	void ownershipBeforeRangeValidation() throws Exception {
		Owned owner = ownedProductWithViewers(1);
		UUID otherCompany = this.data.insertCompany();

		MvcResult result = submit(owner.product(), token(otherCompany), "{\"from\":\"not-a-date\"}");

		assertThat(result.getResponse().getStatus()).isEqualTo(403);
		assertThat(errorCode(result)).isEqualTo("FORBIDDEN_COMPANY");
	}

	@Test
	@DisplayName("ROC-186: 소비자 계정은 403 FORBIDDEN, 토큰이 없으면 401이고 AI를 부르지 않는다")
	void rejectsOtherRolesAndAnonymous() throws Exception {
		Owned owned = ownedProductWithViewers(1);

		String consumerToken = this.tokens.issueAccessToken(this.data.insertConsumer(), AccountRole.CONSUMER);
		MvcResult consumer = submit(owned.product(), consumerToken, PERIOD);
		assertThat(consumer.getResponse().getStatus()).isEqualTo(403);
		assertThat(errorCode(consumer)).isEqualTo("FORBIDDEN");

		MvcResult anonymous = this.mvc
			.perform(post("/api/v1/company/products/" + owned.product().id() + "/insights")
				.contentType("application/json")
				.content(PERIOD))
			.andReturn();
		assertThat(anonymous.getResponse().getStatus()).isEqualTo(401);
		assertThat(this.ai.requests()).isEmpty();
	}

	// ===== 입력 검증 =====

	@ParameterizedTest(name = "[{index}] {0}")
	@ValueSource(strings = { "{\"from\":\"2026/10/27\"}", "{\"to\":\"2026-02-30\"}", "{\"from\":20261027}",
			"{\"from\":\"2026-11-03\",\"to\":\"2026-11-02\"}", "{\"from\":\"2026-11-09\"}" })
	@DisplayName("ROC-186: 날짜 형식이 틀리거나 시작일이 종료일보다 늦으면 400 INVALID_RANGE이고 AI를 부르지 않는다")
	void rejectsInvalidRange(String body) throws Exception {
		Owned owned = ownedProductWithViewers(1);

		MvcResult result = submit(owned, body);

		assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(400);
		assertThat(errorCode(result)).isEqualTo("INVALID_RANGE");
		assertThat(this.ai.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-186: JSON이 아닌 본문은 400 INVALID_INPUT이다")
	void rejectsMalformedJson() throws Exception {
		Owned owned = ownedProductWithViewers(1);

		MvcResult result = submit(owned, "{not json");

		assertThat(result.getResponse().getStatus()).isEqualTo(400);
		assertThat(errorCode(result)).isEqualTo("INVALID_INPUT");
		assertThat(this.ai.requests()).isEmpty();
	}

	// ===== NO_DATA =====

	@Test
	@DisplayName("ROC-186: 고른 기간에 고유 조회자가 0명이면 422 NO_DATA(\"아직 수집된 반응이 없습니다.\")이고 AI를 부르지 않는다")
	void noViewersInPeriodIsNoData() throws Exception {
		Owned owned = ownedProduct();

		MvcResult result = submit(owned, PERIOD);

		assertThat(result.getResponse().getStatus()).isEqualTo(422);
		assertThat(errorCode(result)).isEqualTo("NO_DATA");
		assertThat(text(result, "$.error.message")).isEqualTo("아직 수집된 반응이 없습니다.");
		assertThat(this.ai.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-186: 조회가 다른 기간에만 있으면 NO_DATA이고, 운영 기간과 겹치지 않는 기간도 NO_DATA다")
	void viewersOutsideChosenPeriodIsNoData() throws Exception {
		Owned owned = ownedProductWithViewers(3);

		MvcResult outside = submit(owned, "{\"from\":\"2026-11-03\",\"to\":\"2026-11-04\"}");
		assertThat(outside.getResponse().getStatus()).isEqualTo(422);
		assertThat(errorCode(outside)).isEqualTo("NO_DATA");

		MvcResult beforeListing = submit(owned, "{\"from\":\"2026-09-01\",\"to\":\"2026-09-30\"}");
		assertThat(beforeListing.getResponse().getStatus()).isEqualTo(422);
		assertThat(errorCode(beforeListing)).isEqualTo("NO_DATA");
		assertThat(this.ai.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-186: 구매만 있고 조회가 없으면 고유 조회자 0명이라 NO_DATA다")
	void purchaseWithoutViewIsNoData() throws Exception {
		Owned owned = ownedProduct();
		this.data.purchase(owned.product(), this.data.insertConsumer(), IN_PERIOD);

		MvcResult result = submit(owned, PERIOD);

		assertThat(result.getResponse().getStatus()).isEqualTo(422);
		assertThat(errorCode(result)).isEqualTo("NO_DATA");
	}

	// ===== 중복 접수 =====

	@Test
	@DisplayName("ROC-186: 같은 기업·상품·기간의 진행 중 작업이 있으면 새로 만들지 않고 같은 jobId를 202로 준다(AI는 한 번만 부른다)")
	void duplicateWhileActiveReturnsSameJob() throws Exception {
		Owned owned = ownedProductWithViewers(2);
		String jobId = newJobId();
		aiAccepts(jobId);

		MvcResult first = submit(owned, PERIOD);
		aiAccepts(newJobId());
		aiJobIs(jobId, "RUNNING", "");
		MvcResult second = submit(owned, PERIOD);

		assertThat(first.getResponse().getStatus()).isEqualTo(202);
		assertThat(second.getResponse().getStatus()).isEqualTo(202);
		assertThat(acceptedJobId(second)).isEqualTo(jobId);
		assertThat(text(second, "$.status")).isEqualTo("RUNNING");
		assertThat(text(second, "$.statusUrl")).isEqualTo("/api/v1/ai-jobs/" + jobId);
		assertThat(aiPostCount()).isEqualTo(1);
		// 돌려주기 전에 AI에 한 번 물어 상태를 갱신한다.
		assertThat(aiGetCount(jobId)).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-186·203: 조회 없이 AI가 끝낸 작업은 재접수 때 갱신해 보고, 같은 날 완료 결과라 새로 만들지 않고 그 jobId를 COMPLETED로 준다(ADR-053)")
	void resubmitAfterUnpolledCompletionReusesResult() throws Exception {
		Owned owned = ownedProductWithViewers(2);
		String first = newJobId();
		aiAccepts(first);
		submit(owned, PERIOD);

		aiJobIs(first, "COMPLETED", ",\"traceId\":\"run-1\",\"result\":{\"insight\":{\"summary\":\"요약\"}}");
		aiAccepts(newJobId());
		MvcResult result = submit(owned, PERIOD);

		assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(202);
		assertThat(acceptedJobId(result)).isEqualTo(first);
		assertThat(text(result, "$.status")).isEqualTo("COMPLETED");
		assertThat(aiPostCount()).isEqualTo(1);
		// 갱신한 첫 작업은 끝난 것으로 보관돼 조회에서 AI를 다시 부르지 않고 결과를 준다.
		int calls = aiGetCount(first);
		MvcResult oldJob = getJob(owned.token(), first);
		assertThat(text(oldJob, "$.status")).isEqualTo("COMPLETED");
		assertThat(aiGetCount(first)).isEqualTo(calls);
	}

	@Test
	@DisplayName("ROC-186: 조회 없이 FAILED로 끝난 작업은 재접수 때 알림 로그를 한 번 남기고 새 작업을 만든다")
	void resubmitAfterUnpolledFailureNotifiesOnceAndCreatesNewJob(CapturedOutput output) throws Exception {
		Owned owned = ownedProductWithViewers(2);
		String first = newJobId();
		aiAccepts(first);
		submit(owned, PERIOD);

		aiJobIs(first, "FAILED", ",\"traceId\":\"run-9\",\"error\":{\"code\":\"INSIGHT_VALIDATION_FAILED\","
				+ "\"message\":\"실패\",\"details\":{\"traceId\":\"run-9\",\"attempts\":3}}");
		String second = newJobId();
		aiAccepts(second);
		MvcResult result = submit(owned, PERIOD);

		assertThat(acceptedJobId(result)).isEqualTo(second);
		assertThat(text(getJob(owned.token(), first), "$.status")).isEqualTo("FAILED");
		String all = output.getAll();
		assertThat(countOf(all, "AI_JOB_FAILED")).isEqualTo(1);
		assertThat(all).contains("jobId=" + first).contains("requestId=" + result.getResponse().getHeader("X-Request-Id"));
	}

	@Test
	@DisplayName("ROC-186: 재접수 때 AI가 작업을 모른다(404 JOB_NOT_FOUND)고 하면 그 작업을 지우고 새 작업을 만든다")
	void resubmitWhenAiLostJobCreatesNewJob() throws Exception {
		Owned owned = ownedProductWithViewers(1);
		String first = newJobId();
		aiAccepts(first);
		submit(owned, PERIOD);

		this.ai.respond("GET", jobPath(first), 404,
				"{\"error\":{\"code\":\"JOB_NOT_FOUND\",\"message\":\"작업이 없습니다.\",\"details\":{}}}");
		String second = newJobId();
		aiAccepts(second);
		MvcResult result = submit(owned, PERIOD);

		assertThat(result.getResponse().getStatus()).isEqualTo(202);
		assertThat(acceptedJobId(result)).isEqualTo(second);
		assertThat(getJob(owned.token(), first).getResponse().getStatus()).isEqualTo(404);
	}

	@Test
	@DisplayName("ROC-186: 재접수 때 AI 조회가 실패(503 등)하면 오류 대신 기존 진행 중 작업을 그대로 돌려주고 AI 접수는 부르지 않는다")
	void resubmitWhenAiLookupFailsReturnsExistingJob() throws Exception {
		Owned owned = ownedProductWithViewers(1);
		String first = newJobId();
		aiAccepts(first);
		submit(owned, PERIOD);

		this.ai.respond("GET", jobPath(first), 503,
				"{\"error\":{\"code\":\"AI_BUDGET_EXCEEDED\",\"message\":\"한도\",\"details\":{}}}");
		MvcResult result = submit(owned, PERIOD);

		assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(202);
		assertThat(acceptedJobId(result)).isEqualTo(first);
		assertThat(aiPostCount()).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-186: AI가 이미 보관 중인 jobId로 접수 응답을 주면 덮어쓰지 않고 503 AI_UNAVAILABLE로 거절한다")
	void existingJobIdIsNeverOverwritten() throws Exception {
		Owned first = ownedProductWithViewers(1);
		String jobId = newJobId();
		aiAccepts(jobId);
		assertThat(acceptedJobId(submit(first, PERIOD))).isEqualTo(jobId);

		Owned other = ownedProductWithViewers(1);
		aiAccepts(jobId);
		MvcResult collided = submit(other, PERIOD);

		assertThat(collided.getResponse().getStatus()).isEqualTo(503);
		assertThat(errorCode(collided)).isEqualTo("AI_UNAVAILABLE");
		// 처음 작업은 그대로 첫 기업의 것이고, 다른 기업은 볼 수 없다.
		aiJobIs(jobId, "RUNNING", "");
		assertThat(getJob(first.token(), jobId).getResponse().getStatus()).isEqualTo(200);
		MvcResult forbidden = getJob(other.token(), jobId);
		assertThat(forbidden.getResponse().getStatus()).isEqualTo(403);
	}

	private static int countOf(String text, String needle) {
		int count = 0;
		for (int index = text.indexOf(needle); index >= 0; index = text.indexOf(needle, index + needle.length())) {
			count++;
		}
		return count;
	}

	@Test
	@DisplayName("ROC-186: 생략한 기간과 같은 날짜를 직접 보낸 요청은 같은 기간으로 본다")
	void omittedPeriodAndExplicitSamePeriodAreSameKey() throws Exception {
		Owned owned = ownedProductWithViewers(1);
		String jobId = newJobId();
		aiAccepts(jobId);

		MvcResult omitted = submit(owned, null);
		MvcResult explicit = submit(owned, PERIOD);

		assertThat(acceptedJobId(omitted)).isEqualTo(jobId);
		assertThat(acceptedJobId(explicit)).isEqualTo(jobId);
		assertThat(aiPostCount()).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-186: 기간이나 상품이 다르면 별도 작업이다")
	void differentPeriodOrProductIsDifferentJob() throws Exception {
		Owned owned = ownedProductWithViewers(1);
		String first = newJobId();
		aiAccepts(first);
		assertThat(acceptedJobId(submit(owned, PERIOD))).isEqualTo(first);

		String second = newJobId();
		aiAccepts(second);
		assertThat(acceptedJobId(submit(owned, "{\"from\":\"2026-10-26\",\"to\":\"2026-11-02\"}"))).isEqualTo(second);

		Owned otherProduct = ownedProductWithViewers(1);
		String third = newJobId();
		aiAccepts(third);
		assertThat(acceptedJobId(submit(otherProduct, PERIOD))).isEqualTo(third);
		assertThat(aiPostCount()).isEqualTo(3);
	}

	@Test
	@DisplayName("ROC-186: 같은 기업·상품·기간 접수가 동시에 와도 AI는 한 번만 부르고 모두 같은 jobId를 받는다")
	void concurrentSubmitsCallAiOnce() throws Exception {
		Owned owned = ownedProductWithViewers(2);
		String jobId = newJobId();
		this.ai.respondAfter("POST", INSIGHTS_PATH, 202,
				"{\"jobId\":\"" + jobId + "\",\"type\":\"insight\",\"status\":\"CREATED\"}", 400);
		aiJobIs(jobId, "RUNNING", "");

		int threads = 6;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			CountDownLatch ready = new CountDownLatch(threads);
			CountDownLatch go = new CountDownLatch(1);
			List<Callable<MvcResult>> calls = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				calls.add(() -> {
					ready.countDown();
					go.await();
					return submit(owned, PERIOD);
				});
			}
			List<Future<MvcResult>> futures = new ArrayList<>();
			for (Callable<MvcResult> call : calls) {
				futures.add(pool.submit(call));
			}
			assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
			go.countDown();
			List<String> jobIds = new ArrayList<>();
			for (Future<MvcResult> future : futures) {
				MvcResult result = future.get(20, TimeUnit.SECONDS);
				assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(202);
				jobIds.add(acceptedJobId(result));
			}
			assertThat(jobIds).containsOnly(jobId).hasSize(threads);
		}
		finally {
			pool.shutdownNow();
		}
		assertThat(aiPostCount()).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-186: 서로 다른 기간·상품의 접수는 서로를 기다리지 않는다(한쪽 AI 접수가 느려도 다른 쪽은 바로 끝난다)")
	void differentKeysDoNotWaitForEachOther() throws Exception {
		Owned slow = ownedProductWithViewers(1);
		Owned fast = ownedProductWithViewers(1);
		String slowJob = newJobId();
		String fastJob = newJobId();
		this.ai.respondWhenBodyContains("POST", INSIGHTS_PATH, slow.product().id().toString(), 202,
				"{\"jobId\":\"" + slowJob + "\",\"type\":\"insight\",\"status\":\"CREATED\"}", 2000);
		this.ai.respondWhenBodyContains("POST", INSIGHTS_PATH, fast.product().id().toString(), 202,
				"{\"jobId\":\"" + fastJob + "\",\"type\":\"insight\",\"status\":\"CREATED\"}", 0);

		ExecutorService pool = Executors.newSingleThreadExecutor();
		try {
			Future<MvcResult> slowResult = pool.submit(() -> submit(slow, PERIOD));
			// 느린 쪽 요청이 AI에 닿을 때까지 기다린다(이 시점부터 그 접수가 AI 응답을 기다리는 중이다).
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (aiPostCount() == 0 && System.nanoTime() < deadline) {
				Thread.sleep(10);
			}
			assertThat(aiPostCount()).isEqualTo(1);

			long startedAt = System.nanoTime();
			MvcResult fastResult = submit(fast, PERIOD);
			long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

			assertThat(fastResult.getResponse().getStatus()).as(bodyOf(fastResult)).isEqualTo(202);
			assertThat(acceptedJobId(fastResult)).isEqualTo(fastJob);
			assertThat(elapsedMillis).as("느린 접수를 기다리지 않은 시간(ms)").isLessThan(1000);
			assertThat(slowResult.isDone()).as("느린 접수는 아직 AI 응답을 기다리는 중").isFalse();
			assertThat(acceptedJobId(slowResult.get(20, TimeUnit.SECONDS))).isEqualTo(slowJob);
		}
		finally {
			pool.shutdownNow();
		}
	}

	// ===== AI 오류 =====

	@Test
	@DisplayName("ROC-186: AI가 503 AI_BUDGET_EXCEEDED를 주면 상태·code·message·details를 그대로 전달하고 작업을 남기지 않는다")
	void forwardsBudgetExceededAndKeepsNoJob() throws Exception {
		Owned owned = ownedProductWithViewers(1);
		this.ai.respond("POST", INSIGHTS_PATH, 503,
				"{\"error\":{\"code\":\"AI_BUDGET_EXCEEDED\",\"message\":\"이번 달 AI 사용 한도에 도달했습니다.\",\"details\":{\"resetAt\":\"2026-12-01\"}}}");

		MvcResult result = submit(owned, PERIOD);

		assertThat(result.getResponse().getStatus()).isEqualTo(503);
		assertThat(errorCode(result)).isEqualTo("AI_BUDGET_EXCEEDED");
		assertThat(text(result, "$.error.message")).isEqualTo("이번 달 AI 사용 한도에 도달했습니다.");
		assertThat(text(result, "$.error.details.resetAt")).isEqualTo("2026-12-01");
		assertThat(text(result, "$.error.requestId")).isEqualTo(result.getResponse().getHeader("X-Request-Id"));

		// 작업이 남지 않았으니 다시 접수하면 AI를 다시 부른다(중복으로 막히지 않는다).
		String jobId = newJobId();
		aiAccepts(jobId);
		assertThat(acceptedJobId(submit(owned, PERIOD))).isEqualTo(jobId);
		assertThat(aiPostCount()).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-186: AI의 400 INVALID_INPUT은 500 INTERNAL_ERROR로 바꾸고 AI 원문은 ERROR 로그에만 남긴다")
	void aiInvalidInputBecomesInternalError(CapturedOutput output) throws Exception {
		Owned owned = ownedProductWithViewers(1);
		this.ai.respond("POST", INSIGHTS_PATH, 400,
				"{\"error\":{\"code\":\"INVALID_INPUT\",\"message\":\"unit은 day 또는 week여야 합니다.\",\"details\":{\"fields\":[{\"field\":\"unit\",\"reason\":\"zzz\"}]}}}");

		MvcResult result = submit(owned, PERIOD);

		assertThat(result.getResponse().getStatus()).isEqualTo(500);
		assertThat(errorCode(result)).isEqualTo("INTERNAL_ERROR");
		String body = bodyOf(result);
		assertThat(body).doesNotContain("unit").doesNotContain("fields").doesNotContain("zzz");
		assertThat((Map<String, Object>) JsonPath.read(body, "$.error.details")).isEmpty();
		assertThat(output.getAll()).contains("ERROR")
			.contains("unit은 day 또는 week여야 합니다.")
			.contains("requestId=" + result.getResponse().getHeader("X-Request-Id"));

		// 작업을 남기지 않는다.
		aiAccepts(newJobId());
		assertThat(submit(owned, PERIOD).getResponse().getStatus()).isEqualTo(202);
		assertThat(aiPostCount()).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-186: AI의 400이라도 INVALID_INPUT이 아닌 code는 그대로 전달한다")
	void otherAiClientErrorsAreForwarded() throws Exception {
		Owned owned = ownedProductWithViewers(1);
		this.ai.respond("POST", INSIGHTS_PATH, 400,
				"{\"error\":{\"code\":\"INVALID_RANGE\",\"message\":\"기간이 올바르지 않습니다.\",\"details\":{}}}");

		MvcResult result = submit(owned, PERIOD);

		assertThat(result.getResponse().getStatus()).isEqualTo(400);
		assertThat(errorCode(result)).isEqualTo("INVALID_RANGE");
	}

	@Test
	@DisplayName("ROC-186: AI가 공통 형식이 아닌 오류를 주면 503 AI_UNAVAILABLE이고 작업을 남기지 않는다")
	void aiUnavailableKeepsNoJob() throws Exception {
		Owned owned = ownedProductWithViewers(1);
		// 정해 두지 않은 경로는 가짜 서버가 공통 형식이 아닌 500을 준다.

		MvcResult result = submit(owned, PERIOD);

		assertThat(result.getResponse().getStatus()).isEqualTo(503);
		assertThat(errorCode(result)).isEqualTo("AI_UNAVAILABLE");

		String jobId = newJobId();
		aiAccepts(jobId);
		assertThat(acceptedJobId(submit(owned, PERIOD))).isEqualTo(jobId);
	}

	@Test
	@DisplayName("ROC-186: AI가 경로에 쓸 수 없는 jobId를 주면 503 AI_UNAVAILABLE로 처리하고 작업을 남기지 않는다")
	void unusableAiJobIdIsRejected() throws Exception {
		Owned owned = ownedProductWithViewers(1);
		this.ai.respond("POST", INSIGHTS_PATH, 202,
				"{\"jobId\":\"../admin\",\"type\":\"insight\",\"status\":\"CREATED\"}");

		MvcResult result = submit(owned, PERIOD);

		assertThat(result.getResponse().getStatus()).isEqualTo(503);
		assertThat(errorCode(result)).isEqualTo("AI_UNAVAILABLE");
	}

}
