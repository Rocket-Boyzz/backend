package com.naeilmarket.rocket.insight.controller;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * ROC-230: 저장된 인사이트 생성 기록의 목록·상세 API와 작업 조회 응답의 {@code insightId}(docs/adr/2026-11-09-insight-history.md).
 * PostgreSQL 17과 가짜 AI 서버까지 거쳐 확인한다.
 *
 * <p>
 * 오늘은 2026-11-08 12:00 KST다({@link InsightApiTestBase}). 운영 기간은 2026-10-26~11-08이다.
 */
class InsightHistoryApiTests extends InsightApiTestBase {

	private static final String FROM = "2026-10-26";

	private static final String TO = "2026-11-08";

	private static final String PERIOD = "{\"from\":\"" + FROM + "\",\"to\":\"" + TO + "\"}";

	private static final String RESULT = "{\"traceId\":\"run-1\",\"attempts\":1,\"insight\":{\"summary\":\"관심은 있으나 구매가 적습니다.\"}}";

	/** 2026-11-09 00:00 KST. 오늘 만든 리포트가 있으면 이때부터 새로 만들 수 있다. */
	private static final Instant MIDNIGHT = Instant.parse("2026-11-08T15:00:00Z");

	private static final LocalDate TODAY = LocalDate.parse("2026-11-08");

	@Autowired
	AiJobStore store;

	// ===== 목록 =====

	@Test
	@DisplayName("ROC-230: 같은 상품·같은 기간으로 만든 리포트만 최신순으로 주고, 오늘 만든 것이 없으면 새로 만들 수 있다(AI를 부르지 않음)")
	void listsSamePeriodNewestFirst() throws Exception {
		Owned owned = ownedProduct();
		UUID older = insertInsight(owned, FROM, TO, TODAY.minusDays(2), Instant.parse("2026-11-06T02:00:00Z"), "run-a");
		UUID newer = insertInsight(owned, FROM, TO, TODAY.minusDays(1), Instant.parse("2026-11-07T02:00:00Z"), null);
		// 섞이면 안 되는 기록: 다른 기간, 같은 기업의 다른 상품, 다른 기업.
		insertInsight(owned, "2026-11-01", TO, TODAY.minusDays(1), Instant.parse("2026-11-07T05:00:00Z"), "run-x");
		Owned sibling = new Owned(owned.companyId(), owned.token(),
				this.data.insertListedProduct(owned.companyId(), LISTED_AT));
		insertInsight(sibling, FROM, TO, TODAY.minusDays(1), Instant.parse("2026-11-07T06:00:00Z"), "run-y");
		insertInsight(ownedProduct(), FROM, TO, TODAY.minusDays(1), Instant.parse("2026-11-07T07:00:00Z"), "run-z");

		MvcResult result = history(owned, "?from=" + FROM + "&to=" + TO);

		assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(200);
		Map<String, Object> body = JsonPath.read(bodyOf(result), "$");
		assertThat(body).containsOnlyKeys("from", "to", "items", "canCreateToday")
			.containsEntry("from", FROM)
			.containsEntry("to", TO)
			.containsEntry("canCreateToday", true);
		List<Map<String, Object>> items = JsonPath.read(bodyOf(result), "$.items");
		assertThat(items).containsExactly(
				Map.of("id", newer.toString(), "generatedAt", "2026-11-07T02:00:00Z"),
				Map.of("id", older.toString(), "generatedAt", "2026-11-06T02:00:00Z", "traceId", "run-a"));
		assertThat(aiPostCount()).isZero();
	}

	@Test
	@DisplayName("ROC-230: 오늘(KST, 접수일) 이 기간으로 만든 리포트가 있으면 canCreateToday false와 다음 KST 자정 regenerableAt을 준다")
	void todaysReportDisablesCreation() throws Exception {
		Owned owned = ownedProduct();
		insertInsight(owned, FROM, TO, TODAY.minusDays(1), Instant.parse("2026-11-07T02:00:00Z"), "run-a");
		UUID today = insertInsight(owned, FROM, TO, TODAY, NOW, "run-b");

		MvcResult result = history(owned, "?from=" + FROM + "&to=" + TO);

		assertThat(result.getResponse().getStatus()).isEqualTo(200);
		Map<String, Object> body = JsonPath.read(bodyOf(result), "$");
		assertThat(body).containsEntry("canCreateToday", false).containsEntry("regenerableAt", MIDNIGHT.toString());
		assertThat((String) JsonPath.read(bodyOf(result), "$.items[0].id")).isEqualTo(today.toString());

		// 자정이 지나면 같은 기록으로도 다시 만들 수 있다.
		this.clock.fixAt(MIDNIGHT);
		Map<String, Object> next = JsonPath.read(bodyOf(history(owned, "?from=" + FROM + "&to=" + TO)), "$");
		assertThat(next).containsEntry("canCreateToday", true).doesNotContainKey("regenerableAt");
	}

	@Test
	@DisplayName("ROC-230: 기록이 없으면 빈 목록이다. 조회자가 없어도 NO_DATA로 거절하지 않는다")
	void emptyListWithoutRecords() throws Exception {
		Owned owned = ownedProduct();

		MvcResult result = history(owned, "?from=" + FROM + "&to=" + TO);

		assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(200);
		Map<String, Object> body = JsonPath.read(bodyOf(result), "$");
		assertThat(body).containsEntry("items", List.of()).containsEntry("canCreateToday", true);
	}

	@Test
	@DisplayName("ROC-230: 기간을 생략하면 접수와 같이 운영 기간(진열일~오늘)으로 정규화한다")
	void omittedPeriodIsOperatingPeriod() throws Exception {
		Owned owned = ownedProduct();
		UUID id = insertInsight(owned, FROM, TO, TODAY.minusDays(1), Instant.parse("2026-11-07T02:00:00Z"), "run-a");

		MvcResult result = history(owned, "");

		Map<String, Object> body = JsonPath.read(bodyOf(result), "$");
		assertThat(body).containsEntry("from", FROM).containsEntry("to", TO);
		assertThat((String) JsonPath.read(bodyOf(result), "$.items[0].id")).isEqualTo(id.toString());
	}

	@Test
	@DisplayName("ROC-230: 기간 형식이 틀리거나 시작일이 종료일보다 늦으면 400 INVALID_RANGE다")
	void invalidPeriodIsInvalidRange() throws Exception {
		Owned owned = ownedProduct();

		assertThat(errorCode(history(owned, "?from=2026/10/26"))).isEqualTo("INVALID_RANGE");
		MvcResult reversed = history(owned, "?from=2026-11-08&to=2026-11-01");
		assertThat(reversed.getResponse().getStatus()).isEqualTo(400);
		assertThat(errorCode(reversed)).isEqualTo("INVALID_RANGE");
	}

	@Test
	@DisplayName("ROC-230: 목록 권한은 접수와 같다(다른 기업·기존 상품 403 FORBIDDEN_COMPANY, 없는 상품 404, 소비자 403 FORBIDDEN, 토큰 없음 401)")
	void listPermissions() throws Exception {
		Owned owned = ownedProduct();
		Owned other = ownedProduct();
		insertInsight(owned, FROM, TO, TODAY, NOW, "run-a");

		MvcResult otherCompany = history(owned.product(), other.token(), "");
		assertThat(otherCompany.getResponse().getStatus()).isEqualTo(403);
		assertThat(errorCode(otherCompany)).isEqualTo("FORBIDDEN_COMPANY");
		assertThat(bodyOf(otherCompany)).doesNotContain("run-a");
		assertThat(errorCode(history(this.data.insertExistingProduct(), owned.token(), "")))
			.isEqualTo("FORBIDDEN_COMPANY");
		MvcResult missing = this.mvc
			.perform(get("/api/v1/company/products/" + UUID.randomUUID() + "/insights")
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + owned.token()))
			.andReturn();
		assertThat(missing.getResponse().getStatus()).isEqualTo(404);
		assertThat(errorCode(missing)).isEqualTo("PRODUCT_NOT_FOUND");
		String consumer = this.tokens.issueAccessToken(this.data.insertConsumer(), AccountRole.CONSUMER);
		MvcResult forbidden = history(owned.product(), consumer, "");
		assertThat(forbidden.getResponse().getStatus()).isEqualTo(403);
		assertThat(errorCode(forbidden)).isEqualTo("FORBIDDEN");
		assertThat(this.mvc.perform(get("/api/v1/company/products/" + owned.product().id() + "/insights"))
			.andReturn()
			.getResponse()
			.getStatus()).isEqualTo(401);
	}

	// ===== 상세 =====

	@Test
	@DisplayName("ROC-230: 상세는 저장된 결과 JSON을 그대로 준다(작업 조회 응답의 result와 같은 모양)")
	void detailReturnsStoredResult() throws Exception {
		Owned owned = ownedProduct();
		UUID id = insertInsight(owned, FROM, TO, TODAY, NOW, "run-1");

		MvcResult result = detail(owned.product(), owned.token(), id.toString());

		assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(200);
		assertThat((Map<String, Object>) JsonPath.read(bodyOf(result), "$")).isEqualTo(JsonPath.read(RESULT, "$"));
	}

	@Test
	@DisplayName("ROC-230: 다른 상품의 기록·없는 기록은 404 NOT_FOUND, 다른 기업 상품은 403 FORBIDDEN_COMPANY, 형식이 틀린 ID는 400 INVALID_INPUT이다")
	void detailPermissions() throws Exception {
		Owned owned = ownedProduct();
		UUID id = insertInsight(owned, FROM, TO, TODAY, NOW, "run-1");
		TestProduct sibling = this.data.insertListedProduct(owned.companyId(), LISTED_AT);
		Owned other = ownedProduct();

		MvcResult wrongProduct = detail(sibling, owned.token(), id.toString());
		assertThat(wrongProduct.getResponse().getStatus()).isEqualTo(404);
		assertThat(errorCode(wrongProduct)).isEqualTo("NOT_FOUND");
		assertThat(errorCode(detail(owned.product(), owned.token(), UUID.randomUUID().toString())))
			.isEqualTo("NOT_FOUND");
		MvcResult otherCompany = detail(owned.product(), other.token(), id.toString());
		assertThat(otherCompany.getResponse().getStatus()).isEqualTo(403);
		assertThat(errorCode(otherCompany)).isEqualTo("FORBIDDEN_COMPANY");
		assertThat(bodyOf(otherCompany)).doesNotContain("summary");
		MvcResult malformed = detail(owned.product(), owned.token(), "not-a-uuid");
		assertThat(malformed.getResponse().getStatus()).isEqualTo(400);
		assertThat(errorCode(malformed)).isEqualTo("INVALID_INPUT");
	}

	// ===== 작업 조회의 insightId와 연결 =====

	@Test
	@DisplayName("ROC-230: 완료 조회는 저장된 기록 ID(insightId)를 주고, 그 ID가 목록 첫 항목·상세와 이어진다(서버 메모리에서 사라진 뒤에도 같다)")
	void completedJobLinksToHistory() throws Exception {
		Owned owned = ownedProductWithViewers(2);
		String jobId = newJobId();
		aiAccepts(jobId);
		assertThat(submit(owned, PERIOD).getResponse().getStatus()).isEqualTo(202);

		aiJobIs(jobId, "RUNNING", "");
		Map<String, Object> running = JsonPath.read(bodyOf(getJob(owned.token(), jobId)), "$");
		assertThat(running).doesNotContainKey("insightId");

		this.clock.fixAt(NOW.plus(Duration.ofMinutes(5)));
		aiJobIs(jobId, "COMPLETED", ",\"traceId\":\"run-1\",\"result\":" + RESULT);
		MvcResult completed = getJob(owned.token(), jobId);
		String insightId = text(completed, "$.insightId");
		String generatedAt = text(completed, "$.generatedAt");
		assertThat(insightId).isEqualTo(this.jdbc
			.queryForObject("select id from \"aiInsight\" where \"jobId\" = ?", UUID.class, jobId)
			.toString());

		this.store.remove(jobId);
		assertThat(text(getJob(owned.token(), jobId), "$.insightId")).isEqualTo(insightId);

		MvcResult list = history(owned, "?from=" + FROM + "&to=" + TO);
		assertThat(JsonPath.<List<Map<String, Object>>>read(bodyOf(list), "$.items"))
			.containsExactly(Map.of("id", insightId, "generatedAt", generatedAt, "traceId", "run-1"));
		assertThat(JsonPath.<Boolean>read(bodyOf(list), "$.canCreateToday")).isFalse();
		assertThat((Map<String, Object>) JsonPath.read(bodyOf(detail(owned.product(), owned.token(), insightId)), "$"))
			.isEqualTo(JsonPath.read(RESULT, "$"));
	}

	@Test
	@DisplayName("ROC-230: 실패한 생성은 목록에 없고 작업 조회에도 insightId가 없다")
	void failedJobIsNotListed() throws Exception {
		Owned owned = ownedProductWithViewers(2);
		String jobId = newJobId();
		aiAccepts(jobId);
		submit(owned, PERIOD);
		aiJobIs(jobId, "FAILED",
				",\"traceId\":\"run-1\",\"error\":{\"code\":\"AI_FAILED\",\"message\":\"실패했습니다.\",\"details\":{}}");

		Map<String, Object> failed = JsonPath.read(bodyOf(getJob(owned.token(), jobId)), "$");
		assertThat(failed).containsEntry("status", "FAILED").doesNotContainKey("insightId");

		Map<String, Object> body = JsonPath.read(bodyOf(history(owned, "?from=" + FROM + "&to=" + TO)), "$");
		assertThat(body).containsEntry("items", List.of()).containsEntry("canCreateToday", true);
	}

	// ===== 도우미 =====

	private MvcResult history(Owned owned, String query) throws Exception {
		return history(owned.product(), owned.token(), query);
	}

	private MvcResult history(TestProduct product, String token, String query) throws Exception {
		return this.mvc
			.perform(get("/api/v1/company/products/" + product.id() + "/insights" + query)
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
			.andReturn();
	}

	private MvcResult detail(TestProduct product, String token, String insightId) throws Exception {
		return this.mvc
			.perform(get("/api/v1/company/products/" + product.id() + "/insights/" + insightId)
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
			.andReturn();
	}

	/** 저장된 완료 결과 한 행을 바로 넣는다. 접수 시각은 완료 1분 전이다. */
	private UUID insertInsight(Owned owned, String from, String to, LocalDate requestedDate, Instant completedAt,
			String traceId) {
		return this.jdbc.queryForObject("insert into \"aiInsight\" (\"companyId\", \"productId\", \"fromDate\", \"toDate\", "
				+ "\"jobId\", \"traceId\", result, \"requestedAt\", \"requestedDate\", \"completedAt\") "
				+ "values (?, ?, cast(? as date), cast(? as date), ?, ?, cast(? as jsonb), ?, ?, ?) returning id",
				UUID.class, owned.companyId(), owned.product().id(), from, to, newJobId(), traceId, RESULT,
				Timestamp.from(completedAt.minusSeconds(60)), requestedDate, Timestamp.from(completedAt));
	}

}
