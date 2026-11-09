package com.naeilmarket.rocket.insight.controller;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.ai.client.AiServerClient;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.consumer.entity.AgeGroup;
import com.naeilmarket.rocket.consumer.entity.Gender;
import com.naeilmarket.rocket.dashboard.MetricsTestData;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * ROC-187 AI 인사이트 접수가 AI 서버로 보내는 본문의 {@code input}(ai#67 {@code docs/api/insight-input.md}, ADR
 * 2026-11-04-insight-input)을 PostgreSQL 17과 가짜 AI 서버까지 거쳐 확인한다. 같은 상품·기간의 대시보드 API 응답과 값이 같은지(완료 기준 1),
 * 본문에 개인·기업 값이 없는지(완료 기준 2)를 본다. 이름·값 규칙의 세부는 {@code AiInsightInputMapperTests}가 본다.
 *
 * <p>
 * 이 동작의 TC 시나리오는 아직 {@code .feature}에 없다.
 *
 * <p>
 * 장면(진열 2026-10-26, 오늘 2026-11-08, 기간 10-26 ~ 11-08의 두 주): 20대·여 60명(첫 주, 6명 구매), 30대·여 40명(둘째 주, 24명 구매 = 핵심 타깃),
 * 20대·남 30명(둘째 주, 3명 구매), 10대·남 5명(둘째 주, 구매 없음). 노출은 이 135명과 따로 100명이 더 있다. 테스트 상품은 5,000원·240g이고 카테고리는
 * 파이/케익 표본 13개(중앙값 1,863원)다.
 */
class InsightInputApiTests extends InsightApiTestBase {

	private static final String PERIOD = "{\"from\":\"2026-10-26\",\"to\":\"2026-11-08\"}";

	private static final LocalDate OCT_28 = LocalDate.of(2026, 10, 28);

	private static final LocalDate NOV_3 = LocalDate.of(2026, 11, 3);

	private static final LocalDate NOV_4 = LocalDate.of(2026, 11, 4);

	/** ROC-235 지표 이름(공통 ADR-060). ai 명세 반영 대기라 상수 대신 글자 그대로 적는다. */
	private static final String TEST_PRODUCTS_RATE = "같은 카테고리 다른 테스트 상품 평균 가상 구매 전환율(%)";

	private static final String TEST_PRODUCTS_VIEWERS = "같은 카테고리 다른 테스트 상품 평균 고유 조회자 수";

	/** ai 문서 4절 파이/케익 표본 13개의 판매 가격·전체 중량(g). */
	private static final int[][] PIE_CAKE = { { 5590, 300 }, { 9720, 1053 }, { 4320, 171 }, { 5590, 408 },
			{ 3590, 192 }, { 4590, 468 }, { 5280, 240 }, { 3990, 324 }, { 5590, 408 }, { 4380, 232 }, { 5490, 336 },
			{ 3590, 192 }, { 5090, 215 } };

	/** 지표 SQL을 몇 번 부르는지 센다(실제 동작은 그대로). 인사이트 접수가 대시보드와 같은 계산을 한 번만 하는지 본다. */
	@MockitoSpyBean
	ProductMetricsQuery metricsQuery;

	/** AI를 부르는 순간 트랜잭션이 열려 있는지 본다(실제 동작은 그대로). */
	@MockitoSpyBean
	AiServerClient aiClient;

	// ===== 완료 기준 1: 대시보드와 같은 값 =====

	@Test
	@DisplayName("ROC-187: input의 지표 값은 같은 상품·기간의 대시보드 API(unit=week) 응답 값과 같다(이름 규칙·×100·키 생략 포함)")
	void inputMetricsMatchDashboardResponse() throws Exception {
		Scenario scenario = scenario();
		aiAccepts(newJobId());

		MvcResult submitted = submit(scenario.owned(), PERIOD);
		String dashboard = dashboard(scenario.owned(), "2026-10-26", "2026-11-08");

		assertThat(submitted.getResponse().getStatus()).as(bodyOf(submitted)).isEqualTo(202);
		String sent = lastAiPost().body();
		Map<String, BigDecimal> expected = expectedMetrics(dashboard);
		Map<String, Object> actual = JsonPath.read(sent, "$.input.metrics");
		assertThat(actual.keySet()).containsExactlyInAnyOrderElementsOf(expected.keySet());
		expected.forEach((name, value) -> assertThat(decimal(actual.get(name))).as(name).isEqualByComparingTo(value));
		// 눈으로 확인한 몇 개: 전체 135명 중 33명 구매, 30대 40명 중 24명 구매
		assertThat(decimal(actual.get("고유 조회자 수"))).isEqualByComparingTo("135");
		assertThat(decimal(actual.get("고유 가상 구매자 수"))).isEqualByComparingTo("33");
		assertThat(decimal(actual.get("연령대 30대 가상 구매 전환율(%)"))).isEqualByComparingTo("60");
		assertThat(decimal(actual.get("카테고리 중앙값 대비 가격 차이(%)"))).isEqualByComparingTo("11.8");
		assertThat(actual).containsKey("테스트 상품 100g당 가격(원)").containsKey("고유 노출자 수");
		// 같은 세부 카테고리 기존 상품 40명 중 8명 구매(0.2 → 20%), 이 상품 33/135 ÷ 0.2 = 1.22배(배는 × 100 하지 않는다)
		assertThat(decimal(actual.get("같은 카테고리 기존 상품 평균 가상 구매 전환율(%)"))).isEqualByComparingTo("20");
		assertThat(decimal(actual.get("기존 상품 대비 상대 반응(배)"))).isEqualByComparingTo("1.22");
		// ROC-235: 이 장면에는 다른 기업의 테스트 상품이 없어 대시보드 testProducts가 null이다 → 다른 테스트 상품 평균 키 두 개도 없다
		assertThat((Object) JsonPath.read(dashboard, "$.proposed.categoryBaseline.testProducts")).isNull();
		assertThat(actual.keySet()).noneMatch((name) -> name.contains("다른 테스트 상품"));
	}

	@Test
	@DisplayName("ROC-235: 다른 기업 테스트 상품이 2곳 이상이면 input의 다른 테스트 상품 평균 두 키가 대시보드 testProducts의 전환율(×100)·고유 조회자 수와 같다")
	void inputTestProductsAverageMatchesDashboardWhenTwoOrMoreCompanies() throws Exception {
		Owned owned = ownedWithOtherCompanyTestProducts(new int[][] { { 30, 7 }, { 20, 4 }, { 17, 4 } });
		aiAccepts(newJobId());

		MvcResult submitted = submit(owned, PERIOD);
		String dashboard = dashboard(owned, "2026-10-26", "2026-11-08");

		assertThat(submitted.getResponse().getStatus()).as(bodyOf(submitted)).isEqualTo(202);
		String sent = lastAiPost().body();
		Map<String, Object> metrics = JsonPath.read(sent, "$.input.metrics");
		// 손계산: 다른 기업 3곳의 상품별 고유 수의 합. 조회자 30 + 20 + 17 = 67, 구매자 7 + 4 + 4 = 15, 15 ÷ 67 = 0.2238 → 0.224
		BigDecimal dashboardRate = decimal(JsonPath.read(dashboard, "$.proposed.categoryBaseline.testProducts.conversionRate"));
		BigDecimal dashboardViewers = decimal(JsonPath.read(dashboard, "$.proposed.categoryBaseline.testProducts.uniqueViewers"));
		assertThat(dashboardRate).isEqualByComparingTo("0.224");
		assertThat(dashboardViewers).isEqualByComparingTo("67");
		assertThat(metrics).containsKeys(TEST_PRODUCTS_RATE, TEST_PRODUCTS_VIEWERS);
		assertThat(decimal(metrics.get(TEST_PRODUCTS_RATE))).isEqualByComparingTo(dashboardRate.movePointRight(2));
		assertThat(decimal(metrics.get(TEST_PRODUCTS_RATE))).isEqualByComparingTo("22.4");
		assertThat(decimal(metrics.get(TEST_PRODUCTS_VIEWERS))).isEqualByComparingTo(dashboardViewers);
		assertThat(decimal(metrics.get(TEST_PRODUCTS_VIEWERS))).isEqualByComparingTo("67");
		// 구간·소표본 여부·카테고리 이름은 input에 없다. 다른 지표는 대시보드 값 그대로다(기대값 전체와 키·값이 같다)
		Map<String, BigDecimal> expected = expectedMetrics(dashboard);
		assertThat(expected).containsKeys(TEST_PRODUCTS_RATE, TEST_PRODUCTS_VIEWERS);
		assertThat(metrics.keySet()).containsExactlyInAnyOrderElementsOf(expected.keySet());
		expected.forEach((name, value) -> assertThat(decimal(metrics.get(name))).as(name).isEqualByComparingTo(value));
		assertThat(metrics.keySet()).noneMatch((name) -> name.contains("다른 테스트 상품") && name.contains("구간"));
		// 본문 원문: 지수 표기 없는 일반 숫자이고, 기존 카테고리 비교 키(상대 반응) 바로 뒤에 두 키가 이어진다
		assertThat(sent).contains("\"" + TEST_PRODUCTS_RATE + "\":22.4,").contains("\"" + TEST_PRODUCTS_VIEWERS + "\":67");
		assertThat(sent).doesNotContainPattern(":-?[0-9.]+[eE][+-]?[0-9]");
		int relative = sent.indexOf("\"기존 상품 대비 상대 반응(배)\"");
		int rate = sent.indexOf("\"" + TEST_PRODUCTS_RATE + "\"");
		int viewers = sent.indexOf("\"" + TEST_PRODUCTS_VIEWERS + "\"");
		assertThat(relative).isGreaterThanOrEqualTo(0);
		assertThat(rate).isGreaterThan(relative);
		assertThat(viewers).isGreaterThan(rate);
		assertThat(sent).doesNotContain("testProducts").doesNotContain("categoryName");
		// 판정 카드는 그대로다(대시보드 judgements와 같다)
		assertThat((Object) JsonPath.read(sent, "$.input.judgements"))
			.isEqualTo((Object) JsonPath.read(dashboard, "$.proposed.judgements"));
	}

	@Test
	@DisplayName("ROC-235: 다른 기업 테스트 상품이 2곳 미만이면(대시보드 testProducts null) input에 다른 테스트 상품 평균 두 키가 없다. 기존 평균 키는 그대로 있다")
	void inputOmitsTestProductsAverageWithFewerThanTwoCompanies() throws Exception {
		// 기업 B의 상품 둘(조회자 있음)은 한 기업이라 2곳 미만이다
		Owned owned = ownedWithOtherCompanyTestProducts(new int[][] { { 20, 2 }, { 20, 2 } }, true);
		aiAccepts(newJobId());

		MvcResult submitted = submit(owned, PERIOD);
		String dashboard = dashboard(owned, "2026-10-26", "2026-11-08");

		assertThat(submitted.getResponse().getStatus()).as(bodyOf(submitted)).isEqualTo(202);
		String sent = lastAiPost().body();
		assertThat((Object) JsonPath.read(dashboard, "$.proposed.categoryBaseline.testProducts")).isNull();
		Map<String, Object> metrics = JsonPath.read(sent, "$.input.metrics");
		assertThat(metrics.keySet()).doesNotContain(TEST_PRODUCTS_RATE, TEST_PRODUCTS_VIEWERS);
		assertThat(metrics.keySet()).contains("같은 카테고리 기존 상품 평균 가상 구매 전환율(%)", "기존 상품 대비 상대 반응(배)");
		Map<String, BigDecimal> expected = expectedMetrics(dashboard);
		assertThat(metrics.keySet()).containsExactlyInAnyOrderElementsOf(expected.keySet());
	}

	@Test
	@DisplayName("ROC-187: input의 서버 판정(judgements)·소표본 고객군·핵심 타깃 후보·수집 기준·기간은 대시보드 응답과 같다")
	void inputJudgementsAndGroupsMatchDashboardResponse() throws Exception {
		Scenario scenario = scenario();
		aiAccepts(newJobId());

		submit(scenario.owned(), PERIOD);
		String dashboard = dashboard(scenario.owned(), "2026-10-26", "2026-11-08");

		String sent = lastAiPost().body();
		assertThat((Object) JsonPath.read(sent, "$.input.judgements"))
			.isEqualTo((Object) JsonPath.read(dashboard, "$.proposed.judgements"));
		assertThat((List<String>) JsonPath.read(sent, "$.input.judgements[*].key")).containsExactly("sample", "category",
				"trend", "target", "price");
		assertThat((List<String>) JsonPath.read(sent, "$.input.keyTargetGroups"))
			.containsExactly("연령대 30대", "연령대·성별 30대·여");
		assertThat((List<String>) JsonPath.read(dashboard, "$.proposed.keyTargetGroups")).containsExactly("30대",
				"30대·여");
		// ROC-212: 30대와 30대·여는 40명 중 24명(0.6)으로 같다(동률). 차이 0, 근소(close). 코드는 대시보드 응답과 같다
		assertThat((String) JsonPath.read(dashboard, "$.proposed.keyTargetGap.code")).isEqualTo("close");
		assertThat((String) JsonPath.read(sent, "$.input.keyTargetGap.code")).isEqualTo("close");
		assertThat((Map<String, Object>) JsonPath.read(sent, "$.input.keyTargetGap")).containsOnlyKeys("code");
		assertThat((Object) JsonPath.read(sent, "$.input.metrics['핵심 타깃 1·2위 전환율 차이(%p)']")).isEqualTo(0);
		List<String> small = JsonPath.read(sent, "$.input.smallSampleGroups");
		assertThat(small).containsExactlyElementsOf(expectedSmallSampleGroups(dashboard));
		assertThat(small).contains("연령대 10대", "연령대 40대", "연령대 50대+", "연령대·성별 10대·남", "연령대·성별 10대·여")
			.doesNotContain("연령대 20대", "연령대 30대", "성별 여", "성별 남");
		assertThat((Object) JsonPath.read(sent, "$.input.range"))
			.isEqualTo(Map.of("from", "2026-10-26", "to", "2026-11-08", "unitLabel", "주", "timezone", "Asia/Seoul"));
		assertThat((String) JsonPath.read(sent, "$.input.collectionBasis"))
			.isEqualTo(JsonPath.read(dashboard, "$.collection.basis"));
		assertThat((Boolean) JsonPath.read(sent, "$.input.smallSample"))
			.isEqualTo(JsonPath.read(dashboard, "$.core.smallSample"));
		assertThat((String) JsonPath.read(sent, "$.input.smallSampleRule")).isEqualTo("고유 조회자 30명 미만");
	}

	@Test
	@DisplayName("ROC-212: 핵심 타깃이 전환율 순으로 정렬되고 1·2위 차이가 있으면(distinct), AI 입력의 순서·배수·차이·코드가 대시보드 응답과 같다")
	void inputRankingRatiosAndGapMatchDashboardWhenDistinct() throws Exception {
		Scenario scenario = scenario();
		// 30대 남자 10명(구매 없음)이 더해져 30대는 50명 중 24명(0.48)이 되고, 30대·여(40명 중 24명, 0.6)보다 낮아진다
		viewAndBuy(scenario.owned().product(), 10, 0, NOV_3, AgeGroup.THIRTIES, Gender.MALE);
		aiAccepts(newJobId());

		submit(scenario.owned(), PERIOD);
		String dashboard = dashboard(scenario.owned(), "2026-10-26", "2026-11-08");

		String sent = lastAiPost().body();
		// 손계산. 순위: 30대·여 24/40 = 0.6 > 30대 24/50 = 0.48(연령대 → 성별 → 교차 순서로는 30대가 앞이라 순서가 바뀐다)
		List<String> dashboardGroups = JsonPath.read(dashboard, "$.proposed.keyTargetGroups");
		assertThat(dashboardGroups).containsExactly("30대·여", "30대");
		assertThat((List<String>) JsonPath.read(sent, "$.input.keyTargetGroups")).containsExactly("연령대·성별 30대·여",
				"연령대 30대");
		// 차이: 0.6 − 0.48 = 0.12(12%p) ≥ 1%p → distinct
		assertThat((String) JsonPath.read(dashboard, "$.proposed.keyTargetGap.first")).isEqualTo("30대·여");
		assertThat((String) JsonPath.read(dashboard, "$.proposed.keyTargetGap.second")).isEqualTo("30대");
		assertThat(decimal(JsonPath.read(dashboard, "$.proposed.keyTargetGap.diff"))).isEqualByComparingTo("0.12");
		assertThat((String) JsonPath.read(dashboard, "$.proposed.keyTargetGap.code")).isEqualTo("distinct");
		assertThat((String) JsonPath.read(sent, "$.input.keyTargetGap.code")).isEqualTo("distinct");
		Map<String, Object> metrics = JsonPath.read(sent, "$.input.metrics");
		assertThat(decimal(metrics.get("핵심 타깃 1·2위 전환율 차이(%p)"))).isEqualByComparingTo("12");
		// 배수(전체 33/145): 30대·여 24 × 145 ÷ (40 × 33) = 3480 ÷ 1320 = 2.636 → 2.64, 30대 3480 ÷ (50 × 33) = 2.109 → 2.11, 30대·남 0명 구매 → 0
		assertThat(decimal(metrics.get("연령대·성별 30대·여 전체 대비 배수(배)"))).isEqualByComparingTo("2.64");
		assertThat(decimal(metrics.get("연령대 30대 전체 대비 배수(배)"))).isEqualByComparingTo("2.11");
		assertThat(decimal(metrics.get("연령대·성별 30대·남 전체 대비 배수(배)"))).isEqualByComparingTo("0");
		// 대시보드 순서는 보이는 전환율 내림차순이다(대시보드 segments의 rate로 따로 확인)
		Map<String, BigDecimal> rates = ratesByGroup(dashboard);
		for (int i = 1; i < dashboardGroups.size(); i++) {
			assertThat(rates.get(dashboardGroups.get(i - 1))).isGreaterThanOrEqualTo(rates.get(dashboardGroups.get(i)));
		}
		// 모든 지표(새 지표 포함)가 대시보드 응답에서 이름 규칙대로 펼친 기대값과 같다
		Map<String, BigDecimal> expected = expectedMetrics(dashboard);
		assertThat(metrics.keySet()).containsExactlyInAnyOrderElementsOf(expected.keySet());
		expected.forEach((name, value) -> assertThat(decimal(metrics.get(name))).as(name).isEqualByComparingTo(value));
		// 본문 원문: 지수 표기 없이 12, 배수는 일반 숫자
		assertThat(sent).contains("\"핵심 타깃 1·2위 전환율 차이(%p)\":12").contains("\"keyTargetGap\":{\"code\":\"distinct\"}");
		assertThat(sent).doesNotContainPattern(":-?[0-9.]+[eE][+-]?[0-9]");
		assertThat((String) JsonPath.read(dashboard, "$.proposed.judgements[3].basis"))
			.endsWith(" 상위 두 후보의 전환율 차이가 기준 1%p 이상이라 차이가 있습니다.");
		assertThat((Object) JsonPath.read(sent, "$.input.judgements"))
			.isEqualTo((Object) JsonPath.read(dashboard, "$.proposed.judgements"));
	}

	@Test
	@DisplayName("ROC-212: 핵심 타깃 후보가 2개 미만이면 지표 키와 input.keyTargetGap 키가 없고, 대시보드 keyTargetGap은 null이다")
	void inputOmitsGapWithoutTwoCandidates() throws Exception {
		Owned owned = ownedProduct();
		// 모두 20대·여 한 곳(전체와 전환율이 같다): 후보 0개. 조회 60명 중 6명 구매
		viewAndBuy(owned.product(), 60, 6, OCT_28, AgeGroup.TWENTIES, Gender.FEMALE);
		aiAccepts(newJobId());

		MvcResult submitted = submit(owned, PERIOD);
		String dashboard = dashboard(owned, "2026-10-26", "2026-11-08");

		assertThat(submitted.getResponse().getStatus()).as(bodyOf(submitted)).isEqualTo(202);
		String sent = lastAiPost().body();
		assertThat((Object) JsonPath.read(dashboard, "$.proposed.keyTargetGap")).isNull();
		assertThat((List<String>) JsonPath.read(sent, "$.input.keyTargetGroups")).isEmpty();
		assertThat((Map<String, Object>) JsonPath.read(sent, "$.input")).doesNotContainKey("keyTargetGap");
		Map<String, Object> metrics = JsonPath.read(sent, "$.input.metrics");
		assertThat(metrics.keySet()).doesNotContain("핵심 타깃 1·2위 전환율 차이(%p)");
		// 손계산(전체 6/60). 20대·여 6/60은 전체와 같아 6 × 60 ÷ (60 × 6) = 1배. 조회자 없는 칸은 키가 없다
		assertThat(decimal(metrics.get("연령대·성별 20대·여 전체 대비 배수(배)"))).isEqualByComparingTo("1");
		assertThat(metrics).doesNotContainKey("연령대 10대 전체 대비 배수(배)");
		Map<String, BigDecimal> expected = expectedMetrics(dashboard);
		assertThat(metrics.keySet()).containsExactlyInAnyOrderElementsOf(expected.keySet());
	}

	@Test
	@DisplayName("ROC-187: AI 본문은 { productId, from, to, unit, input }이다. from·to는 요청 기간 그대로이고 input.range는 운영 기간과 겹치는 대시보드 range다")
	void bodyShapeAndRangeFollowDashboard() throws Exception {
		Scenario scenario = scenario();
		aiAccepts(newJobId());

		// 요청 기간이 진열 전까지 넓다(10-01 ~ 11-08). 대시보드는 운영 기간과 겹치는 부분(10-26 ~ 11-08)을 range로 돌려준다.
		MvcResult result = submit(scenario.owned(), "{\"from\":\"2026-10-01\",\"to\":\"2026-11-08\"}");

		assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(202);
		String sent = lastAiPost().body();
		assertThat((Map<String, Object>) JsonPath.read(sent, "$")).containsOnlyKeys("productId", "from", "to", "unit",
				"input");
		assertThat((String) JsonPath.read(sent, "$.productId")).isEqualTo(scenario.owned().product().id().toString());
		assertThat((String) JsonPath.read(sent, "$.from")).isEqualTo("2026-10-01");
		assertThat((String) JsonPath.read(sent, "$.to")).isEqualTo("2026-11-08");
		assertThat((String) JsonPath.read(sent, "$.unit")).isEqualTo("week");
		String dashboard = dashboard(scenario.owned(), "2026-10-01", "2026-11-08");
		assertThat((String) JsonPath.read(dashboard, "$.range.from")).isEqualTo("2026-10-26");
		assertThat((String) JsonPath.read(sent, "$.input.range.from")).isEqualTo("2026-10-26");
		assertThat((String) JsonPath.read(sent, "$.input.range.to")).isEqualTo("2026-11-08");
		assertThat((Map<String, Object>) JsonPath.read(sent, "$.input")).containsOnlyKeys("range", "collectionBasis",
				"smallSampleRule", "smallSample", "metrics", "smallSampleGroups", "keyTargetGroups", "keyTargetGap",
				"judgements");
	}

	@Test
	@DisplayName("ROC-187: 비율은 AI 본문 원문에서 지수 표기 없는 일반 숫자다(15.3 · 60 · 100 같은 모양)")
	void percentsAreWrittenWithoutExponent() throws Exception {
		Scenario scenario = scenario();
		aiAccepts(newJobId());

		submit(scenario.owned(), PERIOD);

		String sent = lastAiPost().body();
		// UUID 안의 16진수 e와 헷갈리지 않게 값 자리(콜론 뒤 숫자)만 본다.
		assertThat(sent).doesNotContainPattern(":-?[0-9.]+[eE][+-]?[0-9]");
		assertThat(sent).containsPattern("\"연령대 30대 가상 구매 전환율\\(%\\)\":60[,}]");
	}

	// ===== 완료 기준 2: 개인·기업 값 없음 =====

	@Test
	@DisplayName("ROC-187: AI 본문에는 소비자 ID·기업 ID·상품명·기업이 쓴 문장이 없다")
	void bodyHasNoPersonalOrCompanyValues() throws Exception {
		Scenario scenario = scenario();
		aiAccepts(newJobId());

		submit(scenario.owned(), PERIOD);

		String sent = lastAiPost().body();
		assertThat(sent).doesNotContain(scenario.owned().companyId().toString())
			.doesNotContain(scenario.owned().product().name())
			.doesNotContain("기업이 쓴 상품 설명")
			.doesNotContain("간편 조리");
		for (UUID consumer : scenario.consumers()) {
			assertThat(sent).doesNotContain(consumer.toString());
		}
		assertThat(sent).doesNotContain("consumerId").doesNotContain("companyId").doesNotContain("nickname");
	}

	// ===== 한 번만 계산 =====

	@Test
	@DisplayName("ROC-187: 접수 한 번에 기간 전체 지표 계산(core 쿼리)은 한 번이다 - NO_DATA 판단과 input이 같은 계산을 쓴다. 직전 칸 노출 집계(ROC-138)만 칸 범위로 한 번 더 부른다")
	void computesMetricsOncePerSubmit() throws Exception {
		Scenario scenario = scenario();
		aiAccepts(newJobId());
		UUID productId = scenario.owned().product().id();
		Instant periodStart = MetricsTestData.kst(LocalDate.of(2026, 10, 26), LocalTime.MIDNIGHT);
		Instant periodEnd = MetricsTestData.kst(LocalDate.of(2026, 11, 9), LocalTime.MIDNIGHT);
		// 입력은 주 단위라 칸은 10-26 주·11-02 주이고, 직전 칸은 10-26 주(10-26~11-01)다
		Instant previousCellEnd = MetricsTestData.kst(LocalDate.of(2026, 11, 2), LocalTime.MIDNIGHT);

		submit(scenario.owned(), PERIOD);

		verify(this.metricsQuery, times(1)).countCore(productId, periodStart, periodEnd);
		verify(this.metricsQuery, times(1)).countCore(productId, periodStart, previousCellEnd);
		verify(this.metricsQuery, times(2)).countCore(any(), any(), any());
		assertThat(aiPostCount()).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-187: 중복 접수(진행 중 작업 재사용)는 같은 jobId를 주고 AI 접수는 한 번만 부른다(지표 계산 횟수는 현재 허용한 동작이라 고정하지 않는다)")
	void duplicateCallsAiOnce() throws Exception {
		Scenario scenario = scenario();
		String jobId = newJobId();
		aiAccepts(jobId);
		submit(scenario.owned(), PERIOD);
		aiJobIs(jobId, "RUNNING", "");

		MvcResult second = submit(scenario.owned(), PERIOD);

		assertThat(acceptedJobId(second)).isEqualTo(jobId);
		assertThat(aiPostCount()).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-187: 지표 계산은 트랜잭션 안에서, AI 호출은 트랜잭션 밖에서 한다(AI 호출 동안 DB 연결·트랜잭션을 잡지 않는다)")
	void callsAiOutsideTransaction() throws Exception {
		Scenario scenario = scenario();
		aiAccepts(newJobId());
		AtomicReference<Boolean> metricsInTransaction = new AtomicReference<>();
		AtomicReference<Boolean> aiInTransaction = new AtomicReference<>();
		doAnswer((invocation) -> {
			metricsInTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
			return invocation.callRealMethod();
		}).when(this.metricsQuery).countCore(any(), any(), any());
		doAnswer((invocation) -> {
			aiInTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
			return invocation.callRealMethod();
		}).when(this.aiClient).submit(any(), any(), any());

		MvcResult result = submit(scenario.owned(), PERIOD);

		assertThat(result.getResponse().getStatus()).as(bodyOf(result)).isEqualTo(202);
		// 지표 계산이 트랜잭션 안이라는 것이 확인돼야 "AI 호출은 밖"이라는 확인이 의미가 있다.
		assertThat(metricsInTransaction.get()).isTrue();
		assertThat(aiInTransaction.get()).isNotNull().isFalse();
	}

	// ===== 권한·NO_DATA: AI를 부르지 않는다 =====

	@Test
	@DisplayName("ROC-187: 다른 기업·기업이 아닌 계정·토큰 없음은 지표 계산도 AI 호출도 하지 않는다")
	void permissionFailuresNeverReachAiOrMetrics() throws Exception {
		Scenario scenario = scenario();
		TestProduct product = scenario.owned().product();

		MvcResult otherCompany = submit(product, token(this.data.insertCompany()), PERIOD);
		MvcResult consumer = submit(product,
				this.tokens.issueAccessToken(this.data.insertConsumer(), AccountRole.CONSUMER), PERIOD);

		assertThat(otherCompany.getResponse().getStatus()).isEqualTo(403);
		assertThat(errorCode(otherCompany)).isEqualTo("FORBIDDEN_COMPANY");
		assertThat(consumer.getResponse().getStatus()).isEqualTo(403);
		assertThat(errorCode(consumer)).isEqualTo("FORBIDDEN");
		assertThat(this.ai.requests()).isEmpty();
		verify(this.metricsQuery, times(0)).countCore(any(), any(), any());
	}

	@Test
	@DisplayName("ROC-187: 고른 기간에 고유 조회자가 0명이면 여전히 422 NO_DATA이고 AI를 부르지 않는다")
	void noDataStillReturns422WithoutCallingAi() throws Exception {
		Owned owned = ownedProduct();
		aiAccepts(newJobId());

		MvcResult result = submit(owned, PERIOD);

		assertThat(result.getResponse().getStatus()).isEqualTo(422);
		assertThat(errorCode(result)).isEqualTo("NO_DATA");
		assertThat(this.ai.requests()).isEmpty();
	}

	// ===== 기대값(대시보드 응답 JSON에서 이름 규칙대로 펼친다) =====

	/** 대시보드 응답({@code unit=week})에서 명세 4·5절대로 기대 지표를 만든다. 값이 없는(null) 지표는 키를 두지 않는다. */
	private static Map<String, BigDecimal> expectedMetrics(String dashboard) {
		Map<String, BigDecimal> expected = new LinkedHashMap<>();
		expected.put("조회 수", decimal(JsonPath.read(dashboard, "$.core.views")));
		expected.put("가상 구매 수", decimal(JsonPath.read(dashboard, "$.core.purchases")));
		expected.put("고유 조회자 수", decimal(JsonPath.read(dashboard, "$.core.uniqueViewers")));
		expected.put("고유 가상 구매자 수", decimal(JsonPath.read(dashboard, "$.core.uniqueBuyers")));
		putPercent(expected, "가상 구매 전환율(%)", JsonPath.read(dashboard, "$.conversionRate"));
		putPercent(expected, "가상 구매 전환율 95% 구간 하한(%)", JsonPath.read(dashboard, "$.proposed.conversionInterval.lower"));
		putPercent(expected, "가상 구매 전환율 95% 구간 상한(%)", JsonPath.read(dashboard, "$.proposed.conversionInterval.upper"));

		Object impression = JsonPath.read(dashboard, "$.proposed.impression");
		if (impression != null) {
			expected.put("고유 노출자 수", decimal(JsonPath.read(dashboard, "$.proposed.impression.uniqueImpressed")));
			putPercent(expected, "노출 대비 조회율(%)", JsonPath.read(dashboard, "$.proposed.impression.viewRate"));
		}
		Object position = JsonPath.read(dashboard, "$.proposed.pricePosition");
		if (position != null) {
			String unit = JsonPath.read(dashboard, "$.proposed.pricePosition.amountUnit");
			expected.put("테스트 상품 100" + unit + "당 가격(원)", decimal(JsonPath.read(dashboard, "$.proposed.pricePosition.unitPrice")));
			expected.put("카테고리 100" + unit + "당 가격 중앙값(원)",
					decimal(JsonPath.read(dashboard, "$.proposed.pricePosition.medianPrice")));
			expected.put("카테고리 100" + unit + "당 가격 25% 값(원)",
					decimal(JsonPath.read(dashboard, "$.proposed.pricePosition.p25Price")));
			expected.put("카테고리 100" + unit + "당 가격 75% 값(원)",
					decimal(JsonPath.read(dashboard, "$.proposed.pricePosition.p75Price")));
			putPercent(expected, "카테고리 중앙값 대비 가격 차이(%)", JsonPath.read(dashboard, "$.proposed.pricePosition.diffRate"));
		}

		Object baseline = JsonPath.read(dashboard, "$.proposed.categoryBaseline");
		if (baseline != null) {
			putPercent(expected, "같은 카테고리 기존 상품 평균 가상 구매 전환율(%)",
					JsonPath.read(dashboard, "$.proposed.categoryBaseline.conversionRate"));
			// 배수는 대시보드 응답 값 그대로다(퍼센트가 아니라 × 100 하지 않는다)
			Object ratio = JsonPath.read(dashboard, "$.proposed.categoryBaseline.ratio");
			if (ratio != null) {
				expected.put("기존 상품 대비 상대 반응(배)", decimal(ratio));
			}
			// ROC-235: 다른 테스트 상품 평균. testProducts가 null이면 두 키 모두 없다(구간은 싣지 않는다)
			Object testProducts = JsonPath.read(dashboard, "$.proposed.categoryBaseline.testProducts");
			if (testProducts != null) {
				putPercent(expected, TEST_PRODUCTS_RATE,
						JsonPath.read(dashboard, "$.proposed.categoryBaseline.testProducts.conversionRate"));
				expected.put(TEST_PRODUCTS_VIEWERS,
						decimal(JsonPath.read(dashboard, "$.proposed.categoryBaseline.testProducts.uniqueViewers")));
			}
		}

		List<Map<String, Object>> trend = JsonPath.read(dashboard, "$.trend");
		List<Map<String, Object>> trendIntervals = JsonPath.read(dashboard, "$.proposed.trendIntervals");
		for (int i = 0; i < trend.size(); i++) {
			Map<String, Object> cell = trend.get(i);
			String prefix = cell.get("period") + " 주 ";
			expected.put(prefix + "조회 수", decimal(cell.get("views")));
			expected.put(prefix + "가상 구매 수", decimal(cell.get("purchases")));
			expected.put(prefix + "고유 조회자 수", decimal(cell.get("uniqueViewers")));
			expected.put(prefix + "고유 가상 구매자 수", decimal(cell.get("uniqueBuyers")));
			putPercent(expected, prefix + "가상 구매 전환율(%)", cell.get("conversionRate"));
			putPercent(expected, prefix + "가상 구매 전환율 95% 구간 하한(%)", trendIntervals.get(i).get("lower"));
			putPercent(expected, prefix + "가상 구매 전환율 95% 구간 상한(%)", trendIntervals.get(i).get("upper"));
		}

		Map<String, Map<String, Object>> segmentIntervals = new LinkedHashMap<>();
		List<Map<String, Object>> intervalList = JsonPath.read(dashboard, "$.proposed.segmentIntervals");
		intervalList.forEach((interval) -> segmentIntervals.put((String) interval.get("group"), interval));
		// ROC-212: 대시보드 proposed.segmentRatios(17칸, 이름은 세 축에서 겹치지 않는다)
		Map<String, Object> segmentRatios = new LinkedHashMap<>();
		List<Map<String, Object>> ratioList = JsonPath.read(dashboard, "$.proposed.segmentRatios");
		ratioList.forEach((ratio) -> segmentRatios.put((String) ratio.get("group"), ratio.get("ratio")));
		String[][] axes = { { "ageGroup", "연령대 " }, { "gender", "성별 " }, { "ageGroupGender", "연령대·성별 " } };
		for (String[] axis : axes) {
			List<Map<String, Object>> cells = JsonPath.read(dashboard, "$.segments." + axis[0]);
			for (Map<String, Object> cell : cells) {
				String prefix = axis[1] + cell.get("group") + " ";
				expected.put(prefix + "고유 조회자 수", decimal(cell.get("uniqueViewers")));
				expected.put(prefix + "고유 가상 구매자 수", decimal(cell.get("uniqueBuyers")));
				putPercent(expected, prefix + "가상 구매 전환율(%)", cell.get("rate"));
				Map<String, Object> interval = segmentIntervals.get((String) cell.get("group"));
				if (!"ageGroupGender".equals(axis[0]) && interval != null) {
					putPercent(expected, prefix + "가상 구매 전환율 95% 구간 하한(%)", interval.get("lower"));
					putPercent(expected, prefix + "가상 구매 전환율 95% 구간 상한(%)", interval.get("upper"));
				}
				// 배수는 대시보드 값 그대로다(× 100 하지 않는다). 값이 없으면(null) 키를 두지 않는다
				assertThat(segmentRatios).as("segmentRatios에 칸이 있어야 한다: " + cell.get("group")).containsKey((String) cell.get("group"));
				Object ratio = segmentRatios.get((String) cell.get("group"));
				if (ratio != null) {
					expected.put(prefix + "전체 대비 배수(배)", decimal(ratio));
				}
			}
		}
		// 1·2위 차이는 대시보드 diff(0~1 비율) × 100(%p)이고, 후보가 2개 미만(null)이면 키가 없다
		Object gap = JsonPath.read(dashboard, "$.proposed.keyTargetGap");
		if (gap != null) {
			expected.put("핵심 타깃 1·2위 전환율 차이(%p)",
					decimal(JsonPath.read(dashboard, "$.proposed.keyTargetGap.diff")).movePointRight(2));
		}
		return expected;
	}

	/** 대시보드 응답 {@code segments} 세 축의 칸 이름 → 보이는 전환율(없으면 제외). */
	private static Map<String, BigDecimal> ratesByGroup(String dashboard) {
		Map<String, BigDecimal> rates = new LinkedHashMap<>();
		for (String axis : List.of("ageGroup", "gender", "ageGroupGender")) {
			List<Map<String, Object>> cells = JsonPath.read(dashboard, "$.segments." + axis);
			for (Map<String, Object> cell : cells) {
				if (cell.get("rate") != null) {
					rates.put((String) cell.get("group"), decimal(cell.get("rate")));
				}
			}
		}
		return rates;
	}

	private static List<String> expectedSmallSampleGroups(String dashboard) {
		List<String> groups = new ArrayList<>();
		String[][] axes = { { "ageGroup", "연령대 " }, { "gender", "성별 " }, { "ageGroupGender", "연령대·성별 " } };
		for (String[] axis : axes) {
			List<Map<String, Object>> cells = JsonPath.read(dashboard, "$.segments." + axis[0]);
			for (Map<String, Object> cell : cells) {
				if (Boolean.TRUE.equals(cell.get("smallSample"))) {
					groups.add(axis[1] + cell.get("group"));
				}
			}
		}
		return groups;
	}

	/** 값이 있을 때만 퍼센트(×100)로 넣는다. JSON 숫자는 글자 그대로 옮겨 부동소수 오차를 피한다. */
	private static void putPercent(Map<String, BigDecimal> expected, String name, Object ratio) {
		if (ratio != null) {
			expected.put(name, decimal(ratio).movePointRight(2));
		}
	}

	private static BigDecimal decimal(Object jsonNumber) {
		return new BigDecimal(String.valueOf(jsonNumber));
	}

	// ===== 준비 =====

	private String dashboard(Owned owned, String from, String to) throws Exception {
		MvcResult result = this.mvc
			.perform(get("/api/v1/company/products/" + owned.product().id() + "/metrics")
				.param("from", from)
				.param("to", to)
				.param("unit", "week")
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + owned.token()))
			.andReturn();
		String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
		assertThat(result.getResponse().getStatus()).as(body).isEqualTo(200);
		return body;
	}

	private Scenario scenario() {
		int categoryId = this.data.insertLeafCategory("g");
		for (int[] sample : PIE_CAKE) {
			this.data.insertExistingProduct(categoryId, sample[0], BigDecimal.valueOf(sample[1]), "g");
		}
		UUID companyId = this.data.insertCompany();
		TestProduct product = this.data.insertListedProduct(companyId, LISTED_AT, categoryId, 5000,
				new BigDecimal("240"), "g");
		Owned owned = new Owned(companyId, token(companyId), product);

		List<UUID> consumers = new ArrayList<>();
		List<UUID> twentiesFemale = viewAndBuy(product, 60, 6, OCT_28, AgeGroup.TWENTIES, Gender.FEMALE);
		List<UUID> thirtiesFemale = viewAndBuy(product, 40, 24, NOV_3, AgeGroup.THIRTIES, Gender.FEMALE);
		List<UUID> twentiesMale = viewAndBuy(product, 30, 3, NOV_3, AgeGroup.TWENTIES, Gender.MALE);
		List<UUID> teensMale = viewAndBuy(product, 5, 0, NOV_4, AgeGroup.TEENS, Gender.MALE);
		// 같은 세부 카테고리 기존 상품: 40명 조회 8명 구매(기존 평균 0.2). 카테고리 비교 지표 2개가 input에 들어간다(ROC-199)
		viewAndBuy(this.data.insertExistingTestProduct(categoryId), 40, 8, NOV_3, AgeGroup.TWENTIES, Gender.FEMALE);
		List<UUID> impressionOnly = this.data.insertConsumers(100);
		for (List<UUID> group : List.of(twentiesFemale, thirtiesFemale, twentiesMale, teensMale, impressionOnly)) {
			this.data.events(product, group, "impression", MetricsTestData.kst(NOV_3, LocalTime.of(11, 0)));
			consumers.addAll(group);
		}
		return new Scenario(owned, consumers);
	}

	/**
	 * 다른 테스트 상품 평균 확인용 장면(ROC-235). 새 세부 카테고리에 자사 테스트 상품(40명 조회 10명 구매)과 기존 상품(60명 조회 6명 구매)을 두고,
	 * {@code others}의 {조회자 수, 구매자 수}마다 새 기업의 테스트 상품을 진열한다. 다른 시나리오의 기대값이 흔들리지 않게 {@link #scenario()}와 따로 둔다.
	 */
	private Owned ownedWithOtherCompanyTestProducts(int[][] others) {
		return ownedWithOtherCompanyTestProducts(others, false);
	}

	/** @param sameCompany {@code true}이면 {@code others}의 상품을 모두 한 기업의 상품으로 둔다 */
	private Owned ownedWithOtherCompanyTestProducts(int[][] others, boolean sameCompany) {
		int categoryId = this.data.insertLeafCategory("g");
		UUID companyId = this.data.insertCompany();
		TestProduct product = this.data.insertListedProduct(companyId, LISTED_AT, categoryId, 5000,
				new BigDecimal("240"), "g");
		viewAndBuy(product, 40, 10, OCT_28, AgeGroup.TWENTIES, Gender.FEMALE);
		viewAndBuy(this.data.insertExistingTestProduct(categoryId), 60, 6, OCT_28, AgeGroup.TWENTIES, Gender.FEMALE);
		UUID sharedCompany = sameCompany ? this.data.insertCompany() : null;
		for (int[] other : others) {
			UUID owner = sameCompany ? sharedCompany : this.data.insertCompany();
			TestProduct otherProduct = this.data.insertListedProduct(owner, LISTED_AT, categoryId, 3000, null, null);
			viewAndBuy(otherProduct, other[0], other[1], OCT_28, AgeGroup.THIRTIES, Gender.MALE);
		}
		return new Owned(companyId, token(companyId), product);
	}

	/** 그 날 12:00 KST에 그 고객군 소비자 viewers명이 조회하고, 그중 buyers명이 13:00에 구매한다. */
	private List<UUID> viewAndBuy(TestProduct product, int viewers, int buyers, LocalDate date, AgeGroup ageGroup,
			Gender gender) {
		List<UUID> consumers = this.data.insertConsumers(viewers, ageGroup, gender);
		this.data.events(product, consumers, "product_view", MetricsTestData.kst(date, LocalTime.NOON));
		if (buyers > 0) {
			this.data.purchases(product, consumers.subList(0, buyers), MetricsTestData.kst(date, LocalTime.of(13, 0)));
		}
		return consumers;
	}

	private record Scenario(Owned owned, List<UUID> consumers) {
	}

}
