package com.naeilmarket.rocket.dashboard.controller;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.dashboard.MetricsTestData;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;
import com.naeilmarket.rocket.support.MutableClock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * ROC-317 가격 평가 분포 {@code proposed.priceSurvey}(FR-039, SCR-023 "가격 평가 분포" 패널, ADR 2026-11-12-price-survey)를
 * PostgreSQL 17(Testcontainers)까지 거쳐 확인한다. 평가는 ROC-314의 {@code priceRating}이고, 기간 기준은 평가 제출 시각이 아니라 주문 시각이다.
 *
 * <p>
 * 진열 시각은 2026-10-26 10:00 KST, 오늘은 2026-11-08 12:00 KST로 시계를 멈춘다. 운영 기간은 2026-10-26 ~ 2026-11-08이다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProductPriceSurveyApiTests {

	private static final Instant LISTED_AT = Instant.parse("2026-10-26T01:00:00Z");

	private static final Instant NOW = Instant.parse("2026-11-08T03:00:00Z");

	/** 운영 기간 안의 한 시각(2026-10-28 12:00 KST). */
	private static final Instant IN_PERIOD = Instant.parse("2026-10-28T03:00:00Z");

	private static final String PRICE_SURVEY = "$.proposed.priceSurvey";

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private MutableClock clock;

	private MetricsTestData data;

	@BeforeEach
	void fixClock() {
		this.clock.fixAt(NOW);
		this.data = new MetricsTestData(this.jdbc);
	}

	@AfterEach
	void resetClock() {
		this.clock.reset();
	}

	// ===== 답별 집계 =====

	@Test
	@DisplayName("ROC-317: 비싸다 3·적절 5·싸다 2이면 응답 수 10, 비율 0.3·0.5·0.2, 소표본이다. 객체는 이 여덟 키뿐이다")
	void countsByAnswer() throws Exception {
		Owned owned = ownedProduct();
		this.data.rateNewOrders(owned.product(), "expensive", 3, IN_PERIOD, IN_PERIOD.plusSeconds(60));
		this.data.rateNewOrders(owned.product(), "fair", 5, IN_PERIOD, IN_PERIOD.plusSeconds(60));
		this.data.rateNewOrders(owned.product(), "cheap", 2, IN_PERIOD, IN_PERIOD.plusSeconds(60));

		String body = okBody(metrics(owned));

		// 개인 단위 값(소비자·주문 ID)과 카테고리 비교 값은 없다
		assertThat((Map<String, Object>) JsonPath.read(body, PRICE_SURVEY)).containsOnlyKeys("responses",
				"expensiveCount", "fairCount", "cheapCount", "expensiveRate", "fairRate", "cheapRate", "smallSample");
		assertThat((Map<String, Object>) JsonPath.read(body, PRICE_SURVEY)).containsEntry("responses", 10)
			.containsEntry("expensiveCount", 3)
			.containsEntry("fairCount", 5)
			.containsEntry("cheapCount", 2)
			.containsEntry("smallSample", true);
		// 원문 그대로 0.3·0.5·0.2다(끝의 0이 없고 지수 표기도 아니다)
		assertThat(rawValue(body, "expensiveRate")).isEqualTo("0.3");
		assertThat(rawValue(body, "fairRate")).isEqualTo("0.5");
		assertThat(rawValue(body, "cheapRate")).isEqualTo("0.2");
	}

	@ParameterizedTest(name = "[{index}] 비싸다 {0}·적절 {1}·싸다 {2} → {3}·{4}·{5}")
	@CsvSource({ "1, 1, 1, 0.333, 0.333, 0.333", "1, 15, 0, 0.063, 0.938, 0", "0, 4, 0, 0, 1, 0" })
	@DisplayName("ROC-317: 비율은 답별 수 ÷ 응답 수를 소수 셋째 자리에서 HALF_UP으로 한 번 반올림한 0~1 값이다")
	void rateRounding(int expensive, int fair, int cheap, String expensiveRate, String fairRate, String cheapRate)
			throws Exception {
		Owned owned = ownedProduct();
		rate(owned.product(), "expensive", expensive);
		rate(owned.product(), "fair", fair);
		rate(owned.product(), "cheap", cheap);

		String body = okBody(metrics(owned));

		assertThat(rawValue(body, "expensiveRate")).isEqualTo(expensiveRate);
		assertThat(rawValue(body, "fairRate")).isEqualTo(fairRate);
		assertThat(rawValue(body, "cheapRate")).isEqualTo(cheapRate);
	}

	@Test
	@DisplayName("ROC-317: 응답 단위는 평가 행 수다. 같은 소비자가 두 주문에서 같은 상품을 평가하면 2건이다(고유 소비자로 줄이지 않는다)")
	void countsRatingRowsNotConsumers() throws Exception {
		Owned owned = ownedProduct();
		UUID consumer = this.data.insertConsumer();
		UUID first = this.data.purchaseOrder(owned.product(), consumer, IN_PERIOD);
		UUID second = this.data.purchaseOrder(owned.product(), consumer, IN_PERIOD.plusSeconds(3600));
		this.data.rate(first, owned.product(), "expensive", IN_PERIOD.plusSeconds(60));
		this.data.rate(second, owned.product(), "expensive", IN_PERIOD.plusSeconds(3660));

		String body = okBody(metrics(owned));

		assertSurvey(body, 2, 2, 0, 0, true);
	}

	@ParameterizedTest(name = "[{index}] 기준 30건, 응답 {0}건 → smallSample {1}")
	@CsvSource({ "29, true", "30, false", "31, false" })
	@DisplayName("ROC-317: 소표본은 응답 수가 30건 미만일 때만이다. 정확히 30건은 소표본이 아니다")
	void smallSampleBoundary(int responses, boolean expected) throws Exception {
		Owned owned = ownedProduct();
		this.data.rateNewOrders(owned.product(), "fair", responses, IN_PERIOD, IN_PERIOD.plusSeconds(60));

		String body = okBody(metrics(owned));

		assertThat((Integer) JsonPath.read(body, PRICE_SURVEY + ".responses")).isEqualTo(responses);
		assertThat((Boolean) JsonPath.read(body, PRICE_SURVEY + ".smallSample")).isEqualTo(expected);
	}

	// ===== 기간: 주문 시각 기준 =====

	@Test
	@DisplayName("ROC-317: 기간은 주문 시각 기준이다. 평가를 기간 뒤에 제출해도 기간 안 주문의 평가는 세고, 기간 밖 주문의 평가는 기간 안에 제출해도 뺀다")
	void periodFollowsOrderTimeNotRatingTime() throws Exception {
		Owned owned = ownedProduct();
		// 요청 기간 2026-10-28 하루(KST). 양 끝 포함이라 00:00:00 이상, 다음 날 00:00:00 미만이다
		Instant dayStart = Instant.parse("2026-10-27T15:00:00Z");
		Instant dayEnd = Instant.parse("2026-10-28T15:00:00Z");
		Instant ratedAfterPeriod = Instant.parse("2026-11-07T03:00:00Z");
		Instant ratedInPeriod = IN_PERIOD.plusSeconds(60);
		// 기간 안 주문: 시작 시각 정각·한낮·끝 직전. 평가는 모두 기간 뒤에 제출
		order(owned, dayStart, "expensive", ratedAfterPeriod);
		order(owned, IN_PERIOD, "fair", ratedAfterPeriod);
		order(owned, dayEnd.minusSeconds(1), "cheap", ratedAfterPeriod);
		// 기간 밖 주문: 시작 1초 전·다음 날 00:00:00 정각. 평가는 기간 안에 제출
		order(owned, dayStart.minusSeconds(1), "expensive", ratedInPeriod);
		order(owned, dayEnd, "expensive", ratedInPeriod);

		String oneDay = okBody(metrics(owned, "from", "2026-10-28", "to", "2026-10-28"));
		String whole = okBody(metrics(owned));

		assertSurvey(oneDay, 3, 1, 1, 1, true);
		// 기간을 생략하면 운영 기간 전체라 다섯 건 모두다
		assertSurvey(whole, 5, 3, 1, 1, true);
	}

	@Test
	@DisplayName("ROC-317: 요청 기간이 운영 기간과 겹치지 않으면 평가가 있어도 priceSurvey는 응답 없음 모양이다(SQL을 부르지 않는 core와 같은 처리)")
	void noOverlapMeansEmptySurvey() throws Exception {
		Owned owned = ownedProduct();
		// 진열 전(10-24) 주문. 정상 경로로는 생기지 않지만 운영 기간 밖이라 세지 않는다
		order(owned, Instant.parse("2026-10-24T03:00:00Z"), "expensive", IN_PERIOD);
		order(owned, IN_PERIOD, "fair", IN_PERIOD.plusSeconds(60));

		String noOverlap = okBody(metrics(owned, "from", "2026-10-20", "to", "2026-10-25"));
		String overlap = okBody(metrics(owned));

		assertThat((String) JsonPath.read(noOverlap, "$.range.from")).isEqualTo("2026-10-20");
		assertEmptySurvey(noOverlap);
		// 운영 기간은 진열일 10-26부터라 진열 전 주문의 평가는 기간 전체에서도 뺀다
		assertSurvey(overlap, 1, 0, 1, 0, true);
	}

	@Test
	@DisplayName("ROC-317: 내린 상품은 운영 기간 끝(내린 날)까지만 센다. 내린 날 뒤 주문의 평가는 뺀다")
	void hiddenProductStopsAtHiddenDay() throws Exception {
		Owned owned = ownedProduct();
		order(owned, Instant.parse("2026-11-04T03:00:00Z"), "expensive", Instant.parse("2026-11-04T04:00:00Z"));
		order(owned, Instant.parse("2026-11-06T03:00:00Z"), "cheap", Instant.parse("2026-11-06T04:00:00Z"));
		// 2026-11-05 10:00 KST
		this.data.hide(owned.product(), Instant.parse("2026-11-05T01:00:00Z"));

		String whole = okBody(metrics(owned));
		String after = okBody(metrics(owned, "from", "2026-11-06", "to", "2026-11-08"));

		assertSurvey(whole, 1, 1, 0, 0, true);
		assertEmptySurvey(after);
	}

	// ===== 응답 없음 =====

	@Test
	@DisplayName("ROC-317: 평가가 없으면 priceSurvey는 객체로 남고 수는 0, 비율은 null, smallSample은 true다(조회·구매가 있어도 같다)")
	void noRatings() throws Exception {
		Owned owned = ownedProduct();
		UUID consumer = this.data.insertConsumer();
		this.data.view(owned.product(), consumer, IN_PERIOD);
		this.data.purchase(owned.product(), consumer, IN_PERIOD.plusSeconds(60));

		String body = okBody(metrics(owned));

		assertEmptySurvey(body);
		assertThat((Integer) JsonPath.read(body, "$.core.purchases")).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-317: 이벤트가 하나도 없는 데이터 없음에서도 priceSurvey는 같은 모양이고, 주문 시각이 기간 안인 평가는 센다(구매 이벤트 유무와 관계없다)")
	void noEventsStillCountsRatings() throws Exception {
		Owned owned = ownedProduct();
		String noRatings = okBody(metrics(owned));
		UUID orderId = this.data.orderWithoutPurchaseEvent(owned.product(), this.data.insertConsumer(), IN_PERIOD);
		this.data.rate(orderId, owned.product(), "fair", IN_PERIOD.plusSeconds(60));

		String withRating = okBody(metrics(owned));

		assertThat((Integer) JsonPath.read(noRatings, "$.core.views")).isZero();
		assertEmptySurvey(noRatings);
		assertThat((Integer) JsonPath.read(withRating, "$.core.purchases")).isZero();
		assertSurvey(withRating, 1, 0, 1, 0, true);
	}

	// ===== 섞이지 않음 =====

	@Test
	@DisplayName("ROC-317: 같은 기업의 다른 상품·다른 기업 상품의 평가는 섞이지 않는다. 같은 주문 안 다른 상품 평가도 센 값에 들어오지 않는다")
	void otherProductsAreNotMixed() throws Exception {
		Owned owned = ownedProduct();
		TestProduct sibling = this.data.insertListedProduct(owned.companyId(), LISTED_AT);
		TestProduct otherCompany = this.data.insertListedProduct(this.data.insertCompany(), LISTED_AT);
		// 이 상품: 싸다 1건. 같은 주문에 다른 두 상품 항목을 더해 각각 비싸다로 평가
		UUID consumer = this.data.insertConsumer();
		UUID mixedOrder = this.data.purchaseOrder(owned.product(), consumer, IN_PERIOD);
		this.data.addOrderItem(mixedOrder, sibling, 1);
		this.data.addOrderItem(mixedOrder, otherCompany, 2);
		this.data.rate(mixedOrder, owned.product(), "cheap", IN_PERIOD.plusSeconds(60));
		this.data.rate(mixedOrder, sibling, "expensive", IN_PERIOD.plusSeconds(60));
		this.data.rate(mixedOrder, otherCompany, "expensive", IN_PERIOD.plusSeconds(60));
		// 다른 상품만 있는 주문들의 평가
		this.data.rateNewOrders(sibling, "expensive", 4, IN_PERIOD, IN_PERIOD.plusSeconds(60));
		this.data.rateNewOrders(otherCompany, "fair", 4, IN_PERIOD, IN_PERIOD.plusSeconds(60));

		String body = okBody(metrics(owned));

		assertSurvey(body, 1, 0, 0, 1, true);
	}

	// ===== 권한 =====

	@Test
	@DisplayName("ROC-317: 다른 기업의 상품이면 403 FORBIDDEN_COMPANY이고 응답에 그 상품의 가격 평가 분포가 없다")
	void otherCompanyIsForbidden() throws Exception {
		Owned owned = ownedProduct();
		this.data.rateNewOrders(owned.product(), "expensive", 3, IN_PERIOD, IN_PERIOD.plusSeconds(60));
		UUID otherCompany = this.data.insertCompany();

		MvcResult result = this.mvc
			.perform(as(get(path(owned.product())), otherCompany, AccountRole.COMPANY))
			.andReturn();

		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(403);
		assertThat((String) JsonPath.read(body(result), "$.error.code")).isEqualTo(ErrorCode.FORBIDDEN_COMPANY.name());
		assertThat(body(result)).doesNotContain("priceSurvey").doesNotContain("expensiveCount");
	}

	// ===== 기존 응답 =====

	@Test
	@DisplayName("ROC-317: 평가는 priceSurvey만 바꾼다. 같은 주문·조회·구매에 평가를 더해도 priceSurvey를 뺀 응답 전체(core·판정 카드 포함)는 그대로다")
	void existingFieldsAreUnchanged() throws Exception {
		Owned owned = ownedProduct();
		List<UUID> orderIds = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			UUID consumer = this.data.insertConsumer();
			this.data.view(owned.product(), consumer, IN_PERIOD);
			orderIds.add(this.data.purchaseOrder(owned.product(), consumer, IN_PERIOD.plusSeconds(60)));
		}
		String before = okBody(metrics(owned));
		for (UUID orderId : orderIds) {
			this.data.rate(orderId, owned.product(), "expensive", IN_PERIOD.plusSeconds(120));
		}

		String after = okBody(metrics(owned));

		assertEmptySurvey(before);
		assertSurvey(after, 3, 3, 0, 0, true);
		assertThat(withoutPriceSurvey(after)).isEqualTo(withoutPriceSurvey(before));
		// 가격 판정 카드는 가격 평가("비싸다" 응답 비율)를 쓰지 않는다
		assertThat((String) JsonPath.read(after, "$.proposed.judgements[4].key")).isEqualTo("price");
		assertThat((Object) JsonPath.read(after, "$.proposed.judgements[4]"))
			.isEqualTo(JsonPath.read(before, "$.proposed.judgements[4]"));
	}

	// ===== 도우미 =====

	private Owned ownedProduct() {
		UUID companyId = this.data.insertCompany();
		return new Owned(companyId, this.data.insertListedProduct(companyId, LISTED_AT));
	}

	/** 새 소비자가 그 시각에 주문(구매 이벤트 포함)하고 그 시각에 평가를 제출한 것으로 한 건 넣는다. */
	private void order(Owned owned, Instant orderedAt, String rating, Instant ratedAt) {
		UUID orderId = this.data.purchaseOrder(owned.product(), this.data.insertConsumer(), orderedAt);
		this.data.rate(orderId, owned.product(), rating, ratedAt);
	}

	/** 한 답을 {@code count}건 넣는다. 0건이면 아무것도 넣지 않는다. */
	private void rate(TestProduct product, String rating, int count) {
		if (count > 0) {
			this.data.rateNewOrders(product, rating, count, IN_PERIOD, IN_PERIOD.plusSeconds(60));
		}
	}

	/** 소유 기업의 토큰으로 지표를 조회한다. params는 이름, 값, 이름, 값… 순서. */
	private MvcResult metrics(Owned owned, String... params) throws Exception {
		MockHttpServletRequestBuilder request = as(get(path(owned.product())), owned.companyId(),
				AccountRole.COMPANY);
		for (int i = 0; i < params.length; i += 2) {
			request.param(params[i], params[i + 1]);
		}
		return this.mvc.perform(request).andReturn();
	}

	private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, UUID accountId,
			AccountRole role) {
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.tokens.issueAccessToken(accountId, role));
	}

	private static String path(TestProduct product) {
		return "/api/v1/company/products/" + product.id() + "/metrics";
	}

	/** 수 네 개와 소표본 여부를 보고, 응답 수가 0이 아니면 비율이 답별 수 ÷ 응답 수와 같은지도 본다. */
	private static void assertSurvey(String body, int responses, int expensive, int fair, int cheap,
			boolean smallSample) {
		Map<String, Object> expected = new LinkedHashMap<>();
		expected.put("responses", responses);
		expected.put("expensiveCount", expensive);
		expected.put("fairCount", fair);
		expected.put("cheapCount", cheap);
		expected.put("smallSample", smallSample);
		Map<String, Object> actual = JsonPath.read(body, PRICE_SURVEY);
		assertThat(actual).containsAllEntriesOf(expected);
		assertRate(actual.get("expensiveRate"), expensive, responses);
		assertRate(actual.get("fairRate"), fair, responses);
		assertRate(actual.get("cheapRate"), cheap, responses);
	}

	private static void assertRate(Object rate, int count, int responses) {
		assertThat(rate).isNotNull();
		assertThat(new BigDecimal(rate.toString()))
			.isEqualByComparingTo(BigDecimal.valueOf(count).divide(BigDecimal.valueOf(responses), 3, RoundingMode.HALF_UP));
	}

	/** 응답 없음 모양: 키는 모두 있고 수는 0, 비율은 null, smallSample은 true. */
	private static void assertEmptySurvey(String body) {
		Map<String, Object> survey = JsonPath.read(body, PRICE_SURVEY);
		assertThat(survey).containsOnlyKeys("responses", "expensiveCount", "fairCount", "cheapCount", "expensiveRate",
				"fairRate", "cheapRate", "smallSample");
		assertThat(survey).containsEntry("responses", 0)
			.containsEntry("expensiveCount", 0)
			.containsEntry("fairCount", 0)
			.containsEntry("cheapCount", 0)
			.containsEntry("expensiveRate", null)
			.containsEntry("fairRate", null)
			.containsEntry("cheapRate", null)
			.containsEntry("smallSample", true);
	}

	/** {@code priceSurvey} 안 한 키의 원문 값. 뒤에 오는 {@code ,}·{@code }}까지 맞춰 0.3을 기대할 때 0.30이 통과하지 않게 한다. */
	private static String rawValue(String body, String key) {
		Matcher matcher = Pattern.compile("\"priceSurvey\":\\{[^}]*\"" + key + "\":([^,}]*)[,}]").matcher(body);
		assertThat(matcher.find()).as(body).isTrue();
		return matcher.group(1);
	}

	/** 응답에서 {@code proposed.priceSurvey}만 뺀 나머지. 키 순서와 값을 그대로 비교한다. */
	private static Object withoutPriceSurvey(String body) {
		Map<String, Object> root = JsonPath.read(body, "$");
		Map<String, Object> proposed = new LinkedHashMap<>((Map<String, Object>) root.get("proposed"));
		proposed.remove("priceSurvey");
		Map<String, Object> copy = new LinkedHashMap<>(root);
		copy.put("proposed", proposed);
		return copy;
	}

	private static String okBody(MvcResult result) throws Exception {
		String body = body(result);
		assertThat(result.getResponse().getStatus()).as(body).isEqualTo(200);
		return body;
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	private record Owned(UUID companyId, TestProduct product) {
	}

}
