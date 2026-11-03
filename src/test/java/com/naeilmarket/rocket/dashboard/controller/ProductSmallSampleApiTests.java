package com.naeilmarket.rocket.dashboard.controller;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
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
import com.naeilmarket.rocket.consumer.entity.AgeGroup;
import com.naeilmarket.rocket.consumer.entity.Gender;
import com.naeilmarket.rocket.dashboard.MetricsTestData;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;
import com.naeilmarket.rocket.support.MutableClock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * ROC-137 소표본·데이터 없음(지표 정의 초안 ROC-157 5.1·5.3절, ADR 2026-11-02-dashboard-small-sample)을 PostgreSQL 17
 * (Testcontainers)까지 거쳐 확인한다. 기준값은 설정 기본값 30명이다. 설정을 바꾼 경우는
 * {@link ProductSmallSampleThresholdApiTests}가 본다.
 *
 * <p>
 * 진열 시각은 2026-10-26(월) 10:00 KST, 오늘은 2026-11-08(일) 12:00 KST로 시계를 멈춘다. 주는 10-26 주와 11-02 주다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProductSmallSampleApiTests {

	private static final LocalDate OCT_26 = LocalDate.of(2026, 10, 26);

	private static final LocalDate OCT_27 = LocalDate.of(2026, 10, 27);

	private static final LocalDate NOV_2 = LocalDate.of(2026, 11, 2);

	private static final LocalDate NOV_3 = LocalDate.of(2026, 11, 3);

	private static final Instant LISTED_AT = MetricsTestData.kst(OCT_26, LocalTime.of(10, 0));

	private static final Instant NOW = MetricsTestData.kst(LocalDate.of(2026, 11, 8), LocalTime.NOON);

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

	// ===== 경계값(초안 5.1절: 30명 미만, 정확히 30명은 소표본 아님) =====

	@ParameterizedTest(name = "[{index}] 고유 조회자 {0}명 → core.smallSample {1}")
	@CsvSource({ "1, true", "29, true", "30, false", "31, false" })
	@DisplayName("ROC-137: 상품 전체의 고유 조회자가 30명 미만이면 core.smallSample은 true다. 30명은 소표본이 아니다")
	void coreSmallSampleBoundary(int viewers, boolean expected) throws Exception {
		Owned owned = ownedProduct();
		insertViewers(owned.product(), viewers, OCT_27);

		String body = okBody(metrics(owned));

		assertThat((Integer) JsonPath.read(body, "$.core.uniqueViewers")).isEqualTo(viewers);
		assertThat((Boolean) JsonPath.read(body, "$.core.smallSample")).isEqualTo(expected);
	}

	@Test
	@DisplayName("ROC-137: 조회 수가 30번 이상이어도 고유 조회자가 29명이면 소표본이다(조회 수가 아니라 사람 수로 판단)")
	void judgesByUniqueViewersNotViews() throws Exception {
		Owned owned = ownedProduct();
		List<UUID> viewers = insertViewers(owned.product(), 29, OCT_27);
		for (UUID viewer : viewers) {
			this.data.view(owned.product(), viewer, kst(OCT_27, 15));
		}

		String body = okBody(metrics(owned, "unit", "week"));

		assertThat((Integer) JsonPath.read(body, "$.core.views")).isEqualTo(58);
		assertThat((Boolean) JsonPath.read(body, "$.core.smallSample")).isTrue();
		assertThat((Integer) JsonPath.read(body, "$.trend[0].views")).isEqualTo(58);
		assertThat((Boolean) JsonPath.read(body, "$.trend[0].smallSample")).isTrue();
	}

	@ParameterizedTest(name = "[{index}] 칸 고유 조회자 {0}명 → trend smallSample {1}")
	@CsvSource({ "29, true", "30, false", "31, false" })
	@DisplayName("ROC-137: 추이의 각 칸(일·주)도 그 칸의 고유 조회자로 따로 판단한다. 조회자가 없는 칸은 소표본이다")
	void trendCellSmallSampleBoundary(int viewers, boolean expected) throws Exception {
		Owned owned = ownedProduct();
		insertViewers(owned.product(), viewers, OCT_27);

		String daily = okBody(metrics(owned, "from", "2026-10-27", "to", "2026-10-28", "unit", "day"));
		String weekly = okBody(metrics(owned, "unit", "week"));

		assertThat(smallSampleByPeriod(daily)).containsExactly(Map.entry("2026-10-27", expected),
				Map.entry("2026-10-28", true));
		assertThat(smallSampleByPeriod(weekly)).containsExactly(Map.entry(OCT_26.toString(), expected),
				Map.entry(NOV_2.toString(), true));
		assertThat((Integer) JsonPath.read(weekly, "$.trend[0].uniqueViewers")).isEqualTo(viewers);
	}

	@Test
	@DisplayName("ROC-137: 상품 전체와 칸은 따로 판단한다. 1주차 20명·2주차 다른 15명이면 core는 35명이라 소표본이 아니고 두 주 칸은 소표본이다")
	void coreAndCellsAreJudgedSeparately() throws Exception {
		Owned owned = ownedProduct();
		insertViewers(owned.product(), 20, OCT_27);
		insertViewers(owned.product(), 15, NOV_3);

		String body = okBody(metrics(owned, "unit", "week"));

		assertThat((Integer) JsonPath.read(body, "$.core.uniqueViewers")).isEqualTo(35);
		assertThat((Boolean) JsonPath.read(body, "$.core.smallSample")).isFalse();
		assertThat(smallSampleByPeriod(body)).containsExactly(Map.entry(OCT_26.toString(), true),
				Map.entry(NOV_2.toString(), true));
	}

	@Test
	@DisplayName("ROC-137: 한 칸에 30명 이상이면 core와 그 칸은 소표본이 아니고, 같은 기간의 다른 칸은 그 칸의 조회자로 판단한다")
	void cellWithEnoughViewersIsNotSmall() throws Exception {
		Owned owned = ownedProduct();
		List<UUID> viewers = insertViewers(owned.product(), 30, OCT_27);
		// 2주차에는 같은 소비자 5명만 다시 본다
		for (UUID viewer : viewers.subList(0, 5)) {
			this.data.view(owned.product(), viewer, kst(NOV_3, 12));
		}

		String body = okBody(metrics(owned, "unit", "week"));

		assertThat((Boolean) JsonPath.read(body, "$.core.smallSample")).isFalse();
		assertThat(smallSampleByPeriod(body)).containsExactly(Map.entry(OCT_26.toString(), false),
				Map.entry(NOV_2.toString(), true));
	}

	// ===== 데이터 없음(초안 5.3절) =====

	@Test
	@DisplayName("ROC-137: 데이터 없음(기간 안 조회·구매 0건)이면 core는 모두 0·smallSample true, conversionRate null, trend는 빈 배열이다(일·주)")
	void noDataShape() throws Exception {
		Owned none = ownedProduct();
		Owned onlyOtherEvents = ownedProduct();
		UUID consumer = this.data.insertConsumer();
		this.data.event(onlyOtherEvents.product(), consumer, "impression", kst(OCT_27, 12));
		this.data.event(onlyOtherEvents.product(), consumer, "cart_add", kst(OCT_27, 12));
		Owned outsideRange = ownedProduct();
		this.data.view(outsideRange.product(), consumer, kst(OCT_27, 12));
		this.data.purchase(outsideRange.product(), consumer, kst(OCT_27, 13));

		for (String unit : List.of("day", "week")) {
			assertNoData(okBody(metrics(none, "unit", unit)));
			assertNoData(okBody(metrics(onlyOtherEvents, "unit", unit)));
			assertNoData(okBody(metrics(outsideRange, "from", "2026-11-02", "to", "2026-11-08", "unit", unit)));
		}
	}

	@Test
	@DisplayName("ROC-137: 운영 기간과 겹치지 않는 요청도 같은 데이터 없음 모양이다(core 0·smallSample true, null, trend [])")
	void noOverlapHasNoDataShape() throws Exception {
		Owned owned = ownedProduct();
		insertViewers(owned.product(), 31, OCT_27);

		assertNoData(okBody(metrics(owned, "from", "2026-10-01", "to", "2026-10-20")));
		assertNoData(okBody(metrics(owned, "from", "2026-11-09", "to", "2026-11-30", "unit", "week")));
	}

	@Test
	@DisplayName("ROC-137: 조회 없이 구매만 있는 기간은 데이터 없음이 아니다. 고유 조회자 0명이라 core와 그 칸은 소표본이다")
	void purchaseOnlyIsSmallSampleNotNoData() throws Exception {
		Owned owned = ownedProduct();
		UUID consumer = this.data.insertConsumer();
		this.data.view(owned.product(), consumer, kst(OCT_27, 12));
		this.data.purchase(owned.product(), consumer, kst(LocalDate.of(2026, 10, 28), 12));

		String body = okBody(metrics(owned, "from", "2026-10-28", "to", "2026-10-28"));

		assertThat((Map<String, Object>) JsonPath.read(body, "$.core")).containsExactlyInAnyOrderEntriesOf(
				Map.of("views", 0, "purchases", 1, "uniqueViewers", 0, "uniqueBuyers", 1, "smallSample", true));
		assertThat((List<Object>) JsonPath.read(body, "$.trend")).hasSize(1);
		assertThat((Boolean) JsonPath.read(body, "$.trend[0].smallSample")).isTrue();
	}

	@Test
	@DisplayName("ROC-137: 고객군 칸도 그 칸의 고유 조회자로 따로 판단한다. 30대·여 30명은 소표본이 아니고 20대·남 29명과 조회자 0명 칸은 소표본이다")
	void segmentSmallSampleBoundary() throws Exception {
		Owned owned = ownedProduct();
		insertViewers(owned.product(), 30, OCT_27, AgeGroup.THIRTIES, Gender.FEMALE);
		insertViewers(owned.product(), 29, OCT_27, AgeGroup.TWENTIES, Gender.MALE);

		String body = okBody(metrics(owned));

		assertThat((Boolean) JsonPath.read(body, "$.core.smallSample")).isFalse();
		assertThat(smallSampleByGroup(body, "ageGroup")).containsExactly(Map.entry("10대", true),
				Map.entry("20대", true), Map.entry("30대", false), Map.entry("40대", true), Map.entry("50대+", true));
		assertThat(smallSampleByGroup(body, "gender")).containsExactly(Map.entry("여", false), Map.entry("남", true));
		assertThat(smallSampleByGroup(body, "ageGroupGender")).contains(Map.entry("30대·여", false),
				Map.entry("20대·남", true), Map.entry("10대·여", true));
		assertThat(smallSampleByGroup(body, "ageGroupGender")).hasSize(10);
	}

	// ===== 도우미 =====

	/** 데이터 없음 응답(초안 5.3절). 고객군({@code segments})은 세 배열이 빈 객체다. */
	private static void assertNoData(String body) {
		assertThat((Map<String, Object>) JsonPath.read(body, "$.core")).as(body)
			.containsExactlyInAnyOrderEntriesOf(Map.of("views", 0, "purchases", 0, "uniqueViewers", 0, "uniqueBuyers", 0,
					"smallSample", true));
		assertThat((Map<String, Object>) JsonPath.read(body, "$")).containsKey("conversionRate");
		assertThat((Object) JsonPath.read(body, "$.conversionRate")).isNull();
		assertThat((Map<String, Object>) JsonPath.read(body, "$")).containsKey("trend");
		assertThat((List<Object>) JsonPath.read(body, "$.trend")).isEmpty();
		for (String axis : List.of("ageGroup", "gender", "ageGroupGender")) {
			assertThat((List<Object>) JsonPath.read(body, "$.segments." + axis)).as(axis).isEmpty();
		}
	}

	/** 그 날 12:00 KST에 서로 다른 소비자 n명이 한 번씩 조회한다. */
	private List<UUID> insertViewers(TestProduct product, int n, LocalDate date) {
		return insertViewers(product, n, date, MetricsTestData.DEFAULT_AGE_GROUP, MetricsTestData.DEFAULT_GENDER);
	}

	/** 그 날 12:00 KST에 그 연령대·성별의 서로 다른 소비자 n명이 한 번씩 조회한다. */
	private List<UUID> insertViewers(TestProduct product, int n, LocalDate date, AgeGroup ageGroup, Gender gender) {
		List<UUID> consumers = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			UUID consumer = this.data.insertConsumer(ageGroup, gender);
			this.data.view(product, consumer, kst(date, 12));
			consumers.add(consumer);
		}
		return consumers;
	}

	/** 고객군 축의 group → smallSample(순서 유지). */
	private static List<Map.Entry<String, Boolean>> smallSampleByGroup(String body, String axis) {
		List<Map<String, Object>> items = JsonPath.read(body, "$.segments." + axis);
		return items.stream()
			.map((item) -> Map.entry((String) item.get("group"), (Boolean) item.get("smallSample")))
			.toList();
	}

	/** trend 칸의 period → smallSample(순서 유지). */
	private static List<Map.Entry<String, Boolean>> smallSampleByPeriod(String body) {
		List<Map<String, Object>> items = JsonPath.read(body, "$.trend");
		return items.stream()
			.map((item) -> Map.entry((String) item.get("period"), (Boolean) item.get("smallSample")))
			.toList();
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

	private static Instant kst(LocalDate date, int hour) {
		return MetricsTestData.kst(date, LocalTime.of(hour, 0));
	}

	private static String okBody(MvcResult result) throws Exception {
		String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
		assertThat(result.getResponse().getStatus()).as(body).isEqualTo(200);
		return body;
	}

	private record Owned(UUID companyId, TestProduct product) {
	}

}
