package com.naeilmarket.rocket.dashboard.controller;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.dashboard.MetricsTestData;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;
import com.naeilmarket.rocket.support.MutableClock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * ROC-135 일·주 추이 {@code trend}(지표 정의 초안 ROC-157 3.3·3.4·5.3절, ADR 2026-11-02-dashboard-trend)를 PostgreSQL 17
 * (Testcontainers)까지 거쳐 확인한다.
 *
 * <p>
 * 진열 시각은 2026-10-26(월) 10:00 KST, 오늘은 2026-11-08(일) 12:00 KST로 시계를 멈춘다. 운영 기간은 2026-10-26 ~ 2026-11-08, 주는
 * 10-26 주와 11-02 주다. 전환 기간은 설정 기본값 7일(168시간)이고, 첫 조회 시각 이상·첫 조회 + 168시간 미만의 구매를 전환으로 본다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProductTrendApiTests {

	private static final LocalDate OCT_26 = LocalDate.of(2026, 10, 26);

	private static final LocalDate NOV_2 = LocalDate.of(2026, 11, 2);

	private static final Instant LISTED_AT = MetricsTestData.kst(OCT_26, LocalTime.of(10, 0));

	private static final Instant NOW = MetricsTestData.kst(LocalDate.of(2026, 11, 8), LocalTime.NOON);

	private static final List<String> TREND_KEYS = List.of("period", "days", "views", "purchases", "uniqueViewers",
			"uniqueBuyers", "conversionRate", "smallSample");

	/** 소표본 기준 기본값(ROC-137). 칸의 smallSample 경계값은 ProductSmallSampleApiTests가 본다. */
	private static final int SMALL_SAMPLE_VIEWERS = 30;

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

	// ===== 산식(초안 3.4절) =====

	@Test
	@DisplayName("ROC-135: 초안 3.4 예(C1~C6, 주 단위) — 1주차 4·3·0.75·구매 1, 2주차 3·2·0.667·구매 3, core 6·4·0.667·구매 4")
	void draftExampleByWeek() throws Exception {
		Owned owned = ownedProduct();
		insertDraftExample(owned.product());

		String body = okBody(metrics(owned, "unit", "week"));

		assertThat(trend(body)).containsExactly(cell(OCT_26, 7, 4, 1, 4, 3, "0.75"),
				cell(NOV_2, 7, 3, 3, 3, 2, "0.667"));
		assertThat((Map<String, Object>) JsonPath.read(body, "$.core")).containsExactlyInAnyOrderEntriesOf(
				Map.of("views", 7, "purchases", 4, "uniqueViewers", 6, "uniqueBuyers", 4, "smallSample", true));
		assertThat(String.valueOf((Object) JsonPath.read(body, "$.conversionRate"))).isEqualTo("0.667");
		assertThat((String) JsonPath.read(body, "$.range.unit")).isEqualTo("week");
	}

	@Test
	@DisplayName("ROC-135: 응답에 trend가 더해지고, 칸의 키는 period·days·views·purchases·uniqueViewers·uniqueBuyers·conversionRate·smallSample(ROC-137)뿐이다")
	void trendShape() throws Exception {
		Owned owned = ownedProduct();
		insertDraftExample(owned.product());

		String body = okBody(metrics(owned, "unit", "week"));

		// segments는 ROC-136이 더했다(ProductSegmentsApiTests)
		assertThat((Map<String, Object>) JsonPath.read(body, "$")).containsOnlyKeys("productId", "range", "collection",
				"core", "conversionRate", "trend", "segments", "proposed");
		for (Map<String, Object> item : (List<Map<String, Object>>) JsonPath.read(body, "$.trend")) {
			assertThat(item.keySet()).containsExactlyInAnyOrderElementsOf(TREND_KEYS);
		}
		assertThat(body.toLowerCase()).doesNotContain("cart").doesNotContain("consumerid");
	}

	@Test
	@DisplayName("ROC-135: 같은 예를 일 단위로 보면 주를 넘긴 C2(11-01 조회 → 11-02 구매)는 11-01 칸의 전환이고, 구매는 11-02 칸에 든다")
	void draftExampleByDay() throws Exception {
		Owned owned = ownedProduct();
		insertDraftExample(owned.product());

		List<Map<String, Object>> trend = trend(okBody(metrics(owned, "unit", "day")));

		assertThat(trend).containsExactly(cell(OCT_26, 1, 0, 0, 0, 0, null), cell(day(27), 1, 1, 0, 1, 1, "1"),
				cell(day(28), 1, 0, 1, 0, 0, null), cell(day(29), 1, 1, 0, 1, 0, "0"), cell(day(30), 1, 1, 0, 1, 1, "1"),
				cell(day(31), 1, 0, 0, 0, 0, null), cell(LocalDate.of(2026, 11, 1), 1, 1, 0, 1, 1, "1"),
				cell(NOV_2, 1, 0, 1, 0, 0, null), cell(LocalDate.of(2026, 11, 3), 1, 1, 1, 1, 1, "1"),
				cell(LocalDate.of(2026, 11, 4), 1, 1, 1, 1, 1, "1"), cell(LocalDate.of(2026, 11, 5), 1, 1, 0, 1, 0, "0"),
				cell(LocalDate.of(2026, 11, 6), 1, 0, 0, 0, 0, null), cell(LocalDate.of(2026, 11, 7), 1, 0, 0, 0, 0, null),
				cell(LocalDate.of(2026, 11, 8), 1, 0, 0, 0, 0, null));
	}

	@Test
	@DisplayName("ROC-135: 칸별 조회 수·구매 수를 더하면 core와 같다(일·주 모두). 칸별 고유 수의 합은 core보다 클 수 있다")
	void viewsAndPurchasesSumToCore() throws Exception {
		Owned owned = ownedProduct();
		insertDraftExample(owned.product());
		UUID repeat = this.data.insertConsumer();
		this.data.view(owned.product(), repeat, kst(day(27), 9));
		this.data.view(owned.product(), repeat, kst(day(27), 10));
		this.data.purchase(owned.product(), repeat, kst(day(27), 11));
		this.data.purchase(owned.product(), repeat, kst(LocalDate.of(2026, 11, 7), 11), 5);

		for (String unit : List.of("day", "week")) {
			String body = okBody(metrics(owned, "unit", unit));
			List<Map<String, Object>> trend = trend(body);

			assertThat(sum(trend, "views")).as(unit).isEqualTo((Integer) JsonPath.read(body, "$.core.views"));
			assertThat(sum(trend, "purchases")).as(unit).isEqualTo((Integer) JsonPath.read(body, "$.core.purchases"));
		}
		String week = okBody(metrics(owned, "unit", "week"));
		assertThat(sum(trend(week), "uniqueViewers")).isGreaterThan((Integer) JsonPath.read(week, "$.core.uniqueViewers"));
	}

	@Test
	@DisplayName("ROC-135: 칸의 uniqueBuyers는 사람 수다. 7일 안에 3번 산 조회자 1명 + 조회만 한 1명 → uniqueBuyers 1·0.5, purchases는 행 수(일·주)")
	void uniqueBuyersCountsPeopleNotPurchases() throws Exception {
		Owned owned = ownedProduct();
		UUID repeatBuyer = this.data.insertConsumer();
		this.data.view(owned.product(), repeatBuyer, kst(day(27), 10));
		this.data.purchase(owned.product(), repeatBuyer, kst(day(27), 11));
		this.data.purchase(owned.product(), repeatBuyer, kst(day(27), 12));
		this.data.purchase(owned.product(), repeatBuyer, kst(day(27), 13));
		this.data.view(owned.product(), this.data.insertConsumer(), kst(day(27), 14));

		String daily = okBody(metrics(owned, "from", "2026-10-27", "to", "2026-10-27", "unit", "day"));
		String weekly = okBody(metrics(owned, "from", "2026-10-27", "to", "2026-10-27", "unit", "week"));

		assertThat(trend(daily)).containsExactly(cell(day(27), 1, 2, 3, 2, 1, "0.5"));
		assertThat(trend(weekly)).containsExactly(cell(OCT_26, 1, 2, 3, 2, 1, "0.5"));
	}

	// ===== 전환 기간(7일) =====

	@ParameterizedTest(name = "[{index}] 첫 조회 + {0} 구매 → 전환 {1}")
	@CsvSource({ "PT0S, 1, 1", "PT1H, 1, 1", "PT167H, 1, 0", "PT167H59M59.999999S, 1, 0", "PT168H, 0, 0",
			"PT168H0.000001S, 0, 0", "PT169H, 0, 0" })
	@DisplayName("ROC-135: 전환은 첫 조회 시각 이상, 첫 조회 + 168시간 미만의 구매다. 168시간 정각은 전환이 아니다. 구매가 칸·R 밖이어도 된다")
	void conversionWindowBoundary(String afterFirstView, int converted, int purchasesInCell) throws Exception {
		Owned owned = ownedProduct();
		UUID consumer = this.data.insertConsumer();
		Instant firstView = kst(day(27), 12);
		this.data.view(owned.product(), consumer, firstView);
		this.data.purchase(owned.product(), consumer, firstView.plus(Duration.parse(afterFirstView)));

		// R = 10-27 하루. 구매는 대부분 R 끝 뒤다.
		String body = okBody(metrics(owned, "from", "2026-10-27", "to", "2026-10-27"));

		assertThat(trend(body))
			.containsExactly(cell(day(27), 1, 1, purchasesInCell, 1, converted, String.valueOf(converted)));
	}

	@Test
	@DisplayName("ROC-135: 칸 안 첫 조회보다 앞선 구매는 그 칸의 전환이 아니다(조회 전에 사고 다시 본 소비자)")
	void purchaseBeforeFirstViewIsNotConversion() throws Exception {
		Owned owned = ownedProduct();
		UUID consumer = this.data.insertConsumer();
		this.data.purchase(owned.product(), consumer, kst(day(27), 10));
		this.data.view(owned.product(), consumer, kst(day(27), 12));
		this.data.view(owned.product(), consumer, kst(day(27), 13));

		String body = okBody(metrics(owned, "from", "2026-10-27", "to", "2026-10-27"));

		assertThat(trend(body)).containsExactly(cell(day(27), 1, 2, 1, 1, 0, "0"));
		// core는 기간 안 구매자라 1명이다(뜻이 다르다)
		assertThat((Integer) JsonPath.read(body, "$.core.uniqueBuyers")).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-135: 전환 기간은 칸 안 첫 조회부터 잰다. 같은 칸의 나중 조회부터 7일 안이어도 첫 조회부터 7일이 지났으면 전환이 아니다")
	void windowStartsAtFirstViewInCell() throws Exception {
		Owned owned = ownedProduct();
		UUID consumer = this.data.insertConsumer();
		this.data.view(owned.product(), consumer, kst(day(27), 9));
		this.data.view(owned.product(), consumer, kst(day(27), 20));
		// 첫 조회 + 7일 + 1시간, 나중 조회 + 7일 - 10시간
		this.data.purchase(owned.product(), consumer, kst(LocalDate.of(2026, 11, 3), 10));

		String body = okBody(metrics(owned, "from", "2026-10-27", "to", "2026-10-27"));

		assertThat(trend(body)).containsExactly(cell(day(27), 1, 2, 0, 1, 0, "0"));
	}

	@Test
	@DisplayName("ROC-135: 다른 상품 구매, cart_add·impression은 조회·구매·전환에 쓰지 않는다")
	void ignoresOtherProductsAndOtherEventTypes() throws Exception {
		Owned owned = ownedProduct();
		TestProduct sibling = this.data.insertListedProduct(owned.companyId(), LISTED_AT);
		TestProduct otherCompany = this.data.insertListedProduct(this.data.insertCompany(), LISTED_AT);
		UUID viewer = this.data.insertConsumer();
		this.data.view(owned.product(), viewer, kst(day(27), 12));
		this.data.event(owned.product(), viewer, "cart_add", kst(day(27), 13));
		this.data.event(owned.product(), viewer, "impression", kst(day(27), 13));
		this.data.purchase(sibling, viewer, kst(day(28), 12));
		this.data.purchase(otherCompany, viewer, kst(day(28), 12));
		this.data.view(sibling, viewer, kst(day(27), 12));
		UUID browsing = this.data.insertConsumer();
		this.data.event(owned.product(), browsing, "impression", kst(day(27), 12));
		this.data.event(owned.product(), browsing, "cart_add", kst(day(27), 12));

		String body = okBody(metrics(owned, "from", "2026-10-27", "to", "2026-10-28"));

		assertThat(trend(body)).containsExactly(cell(day(27), 1, 1, 0, 1, 0, "0"), cell(day(28), 1, 0, 0, 0, 0, null));
	}

	// ===== 날짜·주 경계(초안 3.3절) =====

	@Test
	@DisplayName("ROC-135: 일 단위 칸은 KST 날짜다. 11-01T14:59:59.999999Z는 11-01, 15:00:00Z는 11-02(조회·구매 모두)")
	void dailyCellsUseKstDate() throws Exception {
		Owned owned = ownedProduct();
		Instant lastOfNov1 = Instant.parse("2026-11-01T14:59:59.999999Z");
		Instant firstOfNov2 = Instant.parse("2026-11-01T15:00:00Z");
		UUID a = this.data.insertConsumer();
		UUID b = this.data.insertConsumer();
		this.data.view(owned.product(), a, lastOfNov1);
		this.data.purchase(owned.product(), a, lastOfNov1);
		this.data.view(owned.product(), b, firstOfNov2);
		this.data.purchase(owned.product(), b, firstOfNov2);

		List<Map<String, Object>> daily = trend(okBody(metrics(owned, "from", "2026-11-01", "to", "2026-11-02")));
		List<Map<String, Object>> weekly = trend(
				okBody(metrics(owned, "from", "2026-11-01", "to", "2026-11-02", "unit", "week")));

		assertThat(daily).containsExactly(cell(LocalDate.of(2026, 11, 1), 1, 1, 1, 1, 1, "1"),
				cell(NOV_2, 1, 1, 1, 1, 1, "1"));
		assertThat(weekly).containsExactly(cell(OCT_26, 1, 1, 1, 1, 1, "1"), cell(NOV_2, 1, 1, 1, 1, 1, "1"));
	}

	@Test
	@DisplayName("ROC-135: 주 중간에 시작·끝나는 범위(10-29~11-03)의 주 칸은 period가 월요일(10-26·11-02)이고 days는 4·2다. 범위 밖 날은 세지 않는다")
	void partialWeeksKeepMondayPeriod() throws Exception {
		Owned owned = ownedProduct();
		this.data.view(owned.product(), this.data.insertConsumer(), kst(day(28), 12));
		this.data.view(owned.product(), this.data.insertConsumer(), kst(day(29), 12));
		this.data.view(owned.product(), this.data.insertConsumer(), kst(LocalDate.of(2026, 11, 3), 12));
		this.data.view(owned.product(), this.data.insertConsumer(), kst(LocalDate.of(2026, 11, 4), 12));

		String body = okBody(metrics(owned, "from", "2026-10-29", "to", "2026-11-03", "unit", "week"));

		assertThat(trend(body)).containsExactly(cell(OCT_26, 4, 1, 0, 1, 0, "0"), cell(NOV_2, 2, 1, 0, 1, 0, "0"));
	}

	@Test
	@DisplayName("ROC-135: 수요일(10-28)에 진열한 상품의 첫 주 칸은 진열일 이전 월요일(10-26)이 period이고 days는 5다")
	void firstWeekOfMidweekListing() throws Exception {
		UUID companyId = this.data.insertCompany();
		TestProduct product = this.data.insertListedProduct(companyId, kst(day(28), 10));
		Owned owned = new Owned(companyId, product);
		this.data.view(product, this.data.insertConsumer(), kst(day(28), 12));

		String body = okBody(metrics(owned, "unit", "week"));

		assertThat(trend(body)).containsExactly(cell(OCT_26, 5, 1, 0, 1, 0, "0"), cell(NOV_2, 7, 0, 0, 0, 0, null));
		assertThat((String) JsonPath.read(body, "$.range.from")).isEqualTo("2026-10-28");
	}

	// ===== 빈 칸·데이터 없음(초안 3.1·5.3절) =====

	@Test
	@DisplayName("ROC-135: 데이터가 있으면 범위의 모든 날을 날짜 오름차순으로 내보내고, 빈 날은 0 값·conversionRate null(키는 있음)이다")
	void fillsEmptyDaysWithZero() throws Exception {
		Owned owned = ownedProduct();
		this.data.view(owned.product(), this.data.insertConsumer(), kst(day(27), 12));

		String body = okBody(metrics(owned));
		List<Map<String, Object>> trend = trend(body);

		assertThat(trend).hasSize(14);
		List<String> expectedPeriods = new ArrayList<>();
		for (LocalDate date = OCT_26; !date.isAfter(LocalDate.of(2026, 11, 8)); date = date.plusDays(1)) {
			expectedPeriods.add(date.toString());
		}
		assertThat(trend).extracting((item) -> item.get("period")).containsExactlyElementsOf(expectedPeriods);
		assertThat(trend.get(0)).isEqualTo(cell(OCT_26, 1, 0, 0, 0, 0, null));
		assertThat(trend.get(1)).isEqualTo(cell(day(27), 1, 1, 0, 1, 0, "0"));
		assertThat((Object) JsonPath.read(body, "$.trend[0].conversionRate")).isNull();
		assertThat((Map<String, Object>) JsonPath.read(body, "$.trend[0]")).containsKey("conversionRate");
	}

	@Test
	@DisplayName("ROC-135: 운영 기간보다 넓은 범위(10-20~11-15)는 운영 기간의 날(10-26~11-08)만 칸으로 나온다")
	void trendStaysInsideOperatingPeriod() throws Exception {
		Owned owned = ownedProduct();
		this.data.view(owned.product(), this.data.insertConsumer(), kst(day(27), 12));

		List<Map<String, Object>> trend = trend(
				okBody(metrics(owned, "from", "2026-10-20", "to", "2026-11-15", "unit", "day")));

		assertThat(trend).hasSize(14);
		assertThat(trend.get(0).get("period")).isEqualTo("2026-10-26");
		assertThat(trend.get(trend.size() - 1).get("period")).isEqualTo("2026-11-08");
	}

	@Test
	@DisplayName("ROC-178: 내린 상품(11-04 수요일에 내림)의 추이는 내린 날에서 끝난다. 일 단위 마지막 칸은 11-04, 주 단위 마지막 칸은 11-02 주이고 days는 3이다")
	void hiddenProductTrendEndsOnHiddenDay() throws Exception {
		Owned owned = ownedProduct();
		this.data.view(owned.product(), this.data.insertConsumer(), kst(day(27), 12));
		this.data.view(owned.product(), this.data.insertConsumer(), kst(LocalDate.of(2026, 11, 3), 12));
		this.data.hide(owned.product(), kst(LocalDate.of(2026, 11, 4), 10));

		List<Map<String, Object>> byDay = trend(
				okBody(metrics(owned, "from", "2026-10-20", "to", "2026-11-15", "unit", "day")));
		List<Map<String, Object>> byWeek = trend(okBody(metrics(owned, "unit", "week")));

		assertThat(byDay).hasSize(10);
		assertThat(byDay.get(0).get("period")).isEqualTo("2026-10-26");
		assertThat(byDay.get(byDay.size() - 1)).isEqualTo(cell(LocalDate.of(2026, 11, 4), 1, 0, 0, 0, 0, null));
		assertThat(byWeek).containsExactly(cell(OCT_26, 7, 1, 0, 1, 0, "0"), cell(NOV_2, 3, 1, 0, 1, 0, "0"));
	}

	@Test
	@DisplayName("ROC-135: 조회 없이 구매만 있는 범위도 데이터 없음이 아니다. 그 칸은 purchases 1, uniqueViewers 0, conversionRate null이다")
	void purchaseOnlyIsNotNoData() throws Exception {
		Owned owned = ownedProduct();
		UUID consumer = this.data.insertConsumer();
		this.data.view(owned.product(), consumer, kst(day(27), 12));
		this.data.purchase(owned.product(), consumer, kst(day(28), 12));

		String body = okBody(metrics(owned, "from", "2026-10-28", "to", "2026-10-28"));

		assertThat(trend(body)).containsExactly(cell(day(28), 1, 0, 1, 0, 0, null));
	}

	@Test
	@DisplayName("ROC-135: 데이터 없음(범위 안 조회·구매 0건, impression·cart_add만 있음 포함)이면 trend는 빈 배열이다")
	void noDataMeansEmptyTrend() throws Exception {
		Owned none = ownedProduct();
		Owned onlyOtherEvents = ownedProduct();
		UUID consumer = this.data.insertConsumer();
		this.data.event(onlyOtherEvents.product(), consumer, "impression", kst(day(27), 12));
		this.data.event(onlyOtherEvents.product(), consumer, "cart_add", kst(day(27), 12));
		Owned outsideRange = ownedProduct();
		this.data.view(outsideRange.product(), consumer, kst(day(27), 12));
		this.data.purchase(outsideRange.product(), consumer, kst(day(27), 13));

		for (String unit : List.of("day", "week")) {
			assertEmptyTrend(okBody(metrics(none, "unit", unit)));
			assertEmptyTrend(okBody(metrics(onlyOtherEvents, "unit", unit)));
			assertEmptyTrend(okBody(metrics(outsideRange, "from", "2026-11-02", "to", "2026-11-08", "unit", unit)));
		}
	}

	@Test
	@DisplayName("ROC-135: 운영 기간과 겹치지 않는 요청(진열 전·내일 뒤)은 trend가 빈 배열이다")
	void noOverlapMeansEmptyTrend() throws Exception {
		Owned owned = ownedProduct();
		UUID consumer = this.data.insertConsumer();
		this.data.view(owned.product(), consumer, kst(day(27), 12));
		this.data.view(owned.product(), consumer, Instant.parse("2026-10-10T03:00:00Z"));

		assertEmptyTrend(okBody(metrics(owned, "from", "2026-10-01", "to", "2026-10-20", "unit", "week")));
		assertEmptyTrend(okBody(metrics(owned, "from", "2026-11-09", "to", "2026-11-30")));
	}

	// ===== 도우미 =====

	/**
	 * 초안 3.4절 예. 시각은 모두 KST이고 날짜만 정해져 있어 조회 12:00, 구매 13:00으로 둔다(C4는 같은 날 조회 뒤 구매, C6의 11-04 구매도 그날
	 * 조회 뒤).
	 */
	private void insertDraftExample(TestProduct product) {
		UUID c1 = this.data.insertConsumer();
		this.data.view(product, c1, kst(day(27), 12));
		this.data.purchase(product, c1, kst(day(28), 13));
		UUID c2 = this.data.insertConsumer();
		this.data.view(product, c2, kst(LocalDate.of(2026, 11, 1), 12));
		this.data.purchase(product, c2, kst(NOV_2, 13));
		UUID c3 = this.data.insertConsumer();
		this.data.view(product, c3, kst(day(29), 12));
		UUID c4 = this.data.insertConsumer();
		this.data.view(product, c4, kst(LocalDate.of(2026, 11, 3), 12));
		this.data.purchase(product, c4, kst(LocalDate.of(2026, 11, 3), 13));
		UUID c5 = this.data.insertConsumer();
		this.data.view(product, c5, kst(LocalDate.of(2026, 11, 5), 12));
		UUID c6 = this.data.insertConsumer();
		this.data.view(product, c6, kst(day(30), 12));
		this.data.view(product, c6, kst(LocalDate.of(2026, 11, 4), 12));
		this.data.purchase(product, c6, kst(LocalDate.of(2026, 11, 4), 13));
	}

	private Owned ownedProduct() {
		UUID companyId = this.data.insertCompany();
		return new Owned(companyId, this.data.insertListedProduct(companyId, LISTED_AT));
	}

	/** 소유 기업의 토큰으로 지표를 조회한다. params는 이름, 값, 이름, 값… 순서. */
	private MvcResult metrics(Owned owned, String... params) throws Exception {
		MockHttpServletRequestBuilder request = get("/api/v1/company/products/" + owned.product().id() + "/metrics")
			.header(HttpHeaders.AUTHORIZATION,
					"Bearer " + this.tokens.issueAccessToken(owned.companyId(), AccountRole.COMPANY));
		for (int i = 0; i < params.length; i += 2) {
			request.param(params[i], params[i + 1]);
		}
		return this.mvc.perform(request).andReturn();
	}

	/** 2026-10의 그 날. */
	private static LocalDate day(int dayOfOctober) {
		return LocalDate.of(2026, 10, dayOfOctober);
	}

	private static Instant kst(LocalDate date, int hour) {
		return MetricsTestData.kst(date, LocalTime.of(hour, 0));
	}

	/**
	 * 기대하는 칸. conversionRate는 응답 숫자를 문자열로 바꾼 값(0.75, 0.667, 1, 0)과 비교한다. 0.750·1.0처럼 다른 모양이면 실패한다.
	 * smallSample(ROC-137)은 기본 기준 30명으로 uniqueViewers에서 정한다.
	 */
	private static Map<String, Object> cell(LocalDate period, int days, int views, int purchases, int uniqueViewers,
			int uniqueBuyers, String conversionRate) {
		Map<String, Object> cell = new LinkedHashMap<>();
		cell.put("period", period.toString());
		cell.put("days", days);
		cell.put("views", views);
		cell.put("purchases", purchases);
		cell.put("uniqueViewers", uniqueViewers);
		cell.put("uniqueBuyers", uniqueBuyers);
		cell.put("conversionRate", conversionRate);
		cell.put("smallSample", uniqueViewers < SMALL_SAMPLE_VIEWERS);
		return cell;
	}

	/** 응답 trend를 {@link #cell} 모양으로 바꾼다(conversionRate는 문자열, null은 그대로). */
	private static List<Map<String, Object>> trend(String body) {
		List<Map<String, Object>> items = JsonPath.read(body, "$.trend");
		List<Map<String, Object>> cells = new ArrayList<>();
		for (Map<String, Object> item : items) {
			Map<String, Object> cell = new LinkedHashMap<>(item);
			Object rate = item.get("conversionRate");
			cell.put("conversionRate", (rate != null) ? String.valueOf(rate) : null);
			cells.add(cell);
		}
		return cells;
	}

	private static int sum(List<Map<String, Object>> trend, String key) {
		return trend.stream().mapToInt((item) -> (Integer) item.get(key)).sum();
	}

	private static void assertEmptyTrend(String body) {
		assertThat((Map<String, Object>) JsonPath.read(body, "$")).containsKey("trend");
		assertThat((List<Object>) JsonPath.read(body, "$.trend")).as(body).isEmpty();
	}

	private static String okBody(MvcResult result) throws Exception {
		String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
		assertThat(result.getResponse().getStatus()).as(body).isEqualTo(200);
		return body;
	}

	private record Owned(UUID companyId, TestProduct product) {
	}

}
