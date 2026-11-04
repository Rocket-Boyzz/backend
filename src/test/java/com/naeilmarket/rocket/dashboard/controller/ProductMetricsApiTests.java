package com.naeilmarket.rocket.dashboard.controller;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
import org.junit.jupiter.params.provider.ValueSource;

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
import com.naeilmarket.rocket.common.web.RequestIdFilter;
import com.naeilmarket.rocket.dashboard.MetricsTestData;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;
import com.naeilmarket.rocket.support.MutableClock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * ROC-134 상품·기간별 핵심 지표 {@code GET /company/products/{productId}/metrics}(API 명세서 §10, ADR-016, 지표 정의 초안 ROC-157)를
 * PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 *
 * <p>
 * 진열 시각은 2026-10-26 10:00 KST, 오늘은 2026-11-08 12:00 KST로 시계를 멈춘다. 운영 기간은 2026-10-26 ~ 2026-11-08이다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProductMetricsApiTests {

	private static final Instant LISTED_AT = Instant.parse("2026-10-26T01:00:00Z");

	private static final Instant NOW = Instant.parse("2026-11-08T03:00:00Z");

	/** 운영 기간 안의 한 시각(2026-10-28 12:00 KST). */
	private static final Instant IN_PERIOD = Instant.parse("2026-10-28T03:00:00Z");

	private static final String BASIS = "로그인한 소비자의 상세 조회·가상 구매";

	/** 소표본 기준 기본값(ROC-137, 설정 rocket.dashboard.small-sample-viewers). 경계값은 ProductSmallSampleApiTests가 본다. */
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

	// ===== 산식 =====

	@Test
	@DisplayName("ROC-134: 원천 이벤트와 같은 조회 수·고유 조회자·가상 구매 수·고유 구매자, 전환율 2/3 = 0.667과 응답 모양")
	void coreMetricsMatchSourceEvents() throws Exception {
		Owned owned = ownedProduct();
		UUID c1 = this.data.insertConsumer();
		UUID c2 = this.data.insertConsumer();
		UUID c3 = this.data.insertConsumer();
		this.data.view(owned.product(), c1, IN_PERIOD);
		this.data.view(owned.product(), c1, IN_PERIOD.plusSeconds(60));
		this.data.view(owned.product(), c2, IN_PERIOD);
		this.data.view(owned.product(), c3, IN_PERIOD);
		this.data.purchase(owned.product(), c1, IN_PERIOD.plusSeconds(120));
		this.data.purchase(owned.product(), c1, IN_PERIOD.plusSeconds(180));
		this.data.purchase(owned.product(), c2, IN_PERIOD.plusSeconds(120));

		String body = okBody(metrics(owned));

		// trend는 ROC-135(ProductTrendApiTests), segments는 ROC-136(ProductSegmentsApiTests), proposed는 ROC-138(ProductJudgementsApiTests)이 더했다
		assertThat((Map<String, Object>) JsonPath.read(body, "$")).containsOnlyKeys("productId", "range", "collection",
				"core", "conversionRate", "trend", "segments", "proposed");
		assertThat((String) JsonPath.read(body, "$.productId")).isEqualTo(owned.product().id().toString());
		assertThat((Map<String, Object>) JsonPath.read(body, "$.range")).containsExactlyInAnyOrderEntriesOf(
				Map.of("from", "2026-10-26", "to", "2026-11-08", "unit", "day", "timezone", "Asia/Seoul"));
		assertThat((Map<String, Object>) JsonPath.read(body, "$.collection")).containsOnlyKeys("listedAt", "basis");
		assertThat(Instant.parse(JsonPath.read(body, "$.collection.listedAt"))).isEqualTo(LISTED_AT);
		assertThat((String) JsonPath.read(body, "$.collection.basis")).isEqualTo(BASIS);
		assertThat((Map<String, Object>) JsonPath.read(body, "$.core")).containsExactlyInAnyOrderEntriesOf(
				Map.of("views", 4, "purchases", 3, "uniqueViewers", 3, "uniqueBuyers", 2, "smallSample", true));
		assertRawRate(body, "0.667");
	}

	@ParameterizedTest(name = "[{index}] {1}/{0} = {2}")
	@CsvSource({ "3, 2, 0.667", "8, 1, 0.125", "6, 1, 0.167", "16, 1, 0.063", "100, 15, 0.15" })
	@DisplayName("ROC-134: 전환율은 고유 구매자 ÷ 고유 조회자를 소수 셋째 자리에서 HALF_UP으로 한 번 반올림한 0~1 비율이다")
	void conversionRateRounding(int viewers, int buyers, String expected) throws Exception {
		Owned owned = ownedProduct();
		for (int i = 0; i < viewers; i++) {
			UUID consumerId = this.data.insertConsumer();
			this.data.view(owned.product(), consumerId, IN_PERIOD);
			if (i < buyers) {
				this.data.purchase(owned.product(), consumerId, IN_PERIOD.plusSeconds(60));
			}
		}

		String body = okBody(metrics(owned));

		assertRawRate(body, expected);
		assertThat(rate(body)).isEqualByComparingTo(expected);
	}

	@Test
	@DisplayName("ROC-134: purchases는 구매 이벤트 행 수다. 수량 3인 구매 1건이면 3이 아니라 1이다(quantity 합이 아님)")
	void purchasesCountRowsNotQuantity() throws Exception {
		Owned owned = ownedProduct();
		UUID consumer = this.data.insertConsumer();
		this.data.view(owned.product(), consumer, IN_PERIOD);
		this.data.purchase(owned.product(), consumer, IN_PERIOD.plusSeconds(60), 3);

		String body = okBody(metrics(owned));

		assertCore(body, 1, 1, 1, 1);
		assertRawRate(body, "1");
	}

	@Test
	@DisplayName("ROC-134: 이벤트가 없으면 core는 모두 0이고 conversionRate는 null이다(키는 있다)")
	void noEventsMeansNullRate() throws Exception {
		Owned owned = ownedProduct();

		String body = okBody(metrics(owned));

		assertCore(body, 0, 0, 0, 0);
		assertThat((Map<String, Object>) JsonPath.read(body, "$")).containsKey("conversionRate");
		assertThat((Object) JsonPath.read(body, "$.conversionRate")).isNull();
	}

	@Test
	@DisplayName("ROC-134: 고유 조회자가 0이면 구매가 있어도 conversionRate는 null이다(0으로 채우지 않는다)")
	void zeroViewersWithPurchaseMeansNullRate() throws Exception {
		Owned owned = ownedProduct();
		this.data.purchase(owned.product(), this.data.insertConsumer(), IN_PERIOD);

		String body = okBody(metrics(owned));

		assertCore(body, 0, 1, 0, 1);
		assertThat((Object) JsonPath.read(body, "$.conversionRate")).isNull();
	}

	@Test
	@DisplayName("ROC-134: impression·cart_add는 조회·구매·고유 수·전환율에 쓰지 않는다(BR-008)")
	void ignoresImpressionAndCartAdd() throws Exception {
		Owned owned = ownedProduct();
		UUID viewer = this.data.insertConsumer();
		UUID buyer = this.data.insertConsumer();
		this.data.view(owned.product(), viewer, IN_PERIOD);
		this.data.view(owned.product(), buyer, IN_PERIOD);
		this.data.purchase(owned.product(), buyer, IN_PERIOD);
		// 조회도 구매도 하지 않은 소비자의 노출·담기, 조회한 소비자의 노출·담기
		UUID browsing = this.data.insertConsumer();
		this.data.event(owned.product(), browsing, "impression", IN_PERIOD);
		this.data.event(owned.product(), browsing, "cart_add", IN_PERIOD);
		this.data.event(owned.product(), viewer, "impression", IN_PERIOD);
		this.data.event(owned.product(), viewer, "cart_add", IN_PERIOD);

		String body = okBody(metrics(owned));

		assertCore(body, 2, 1, 2, 1);
		assertThat(rate(body)).isEqualByComparingTo("0.5");
		// 응답 전체의 키 경로를 훑는다. 장바구니 지표는 어디에도 없고, 노출은 ROC-138부터 서버 판정의 노출 대비 조회율
		// (proposed.impression, FR-047)에만 쓴다. core·trend·segments에는 쓰지 않는다
		List<String> paths = new ArrayList<>();
		collectKeyPaths(JsonPath.parse(body).json(), "", paths);
		assertThat(paths).as("응답 키 경로").contains("proposed.impression.uniqueImpressed");
		assertThat(paths).noneMatch((path) -> path.toLowerCase(Locale.ROOT).contains("cart"));
		assertThat(paths).filteredOn((path) -> path.toLowerCase(Locale.ROOT).contains("impression"))
			.isNotEmpty()
			.allMatch((path) -> path.startsWith("proposed.impression"));
		assertThat((Integer) JsonPath.read(body, "$.proposed.impression.uniqueImpressed")).isEqualTo(2);
		// 노출한 2명(browsing·viewer) 중 조회도 한 소비자는 viewer 1명이다
		assertThat(JsonPath.<Number>read(body, "$.proposed.impression.viewRate").doubleValue()).isEqualTo(0.5);
	}

	@Test
	@DisplayName("ROC-134: 다른 상품(같은 기업·다른 기업)의 이벤트는 섞이지 않는다")
	void otherProductsAreNotMixed() throws Exception {
		Owned owned = ownedProduct();
		TestProduct sibling = this.data.insertListedProduct(owned.companyId(), LISTED_AT);
		TestProduct otherCompany = this.data.insertListedProduct(this.data.insertCompany(), LISTED_AT);
		UUID consumer = this.data.insertConsumer();
		this.data.view(owned.product(), consumer, IN_PERIOD);
		for (TestProduct other : List.of(sibling, otherCompany)) {
			UUID otherConsumer = this.data.insertConsumer();
			this.data.view(other, otherConsumer, IN_PERIOD);
			this.data.view(other, consumer, IN_PERIOD);
			this.data.purchase(other, consumer, IN_PERIOD);
			this.data.purchase(other, otherConsumer, IN_PERIOD);
		}

		String body = okBody(metrics(owned));

		assertCore(body, 1, 0, 1, 0);
		assertThat(rate(body)).isEqualByComparingTo("0");
	}

	@Test
	@DisplayName("ROC-134: 탈퇴한 소비자의 이벤트도 센다(이벤트 보존)")
	void countsWithdrawnConsumers() throws Exception {
		Owned owned = ownedProduct();
		UUID withdrawn = this.data.insertWithdrawnConsumer();
		this.data.view(owned.product(), withdrawn, IN_PERIOD);
		this.data.purchase(owned.product(), withdrawn, IN_PERIOD);

		assertCore(okBody(metrics(owned)), 1, 1, 1, 1);
	}

	@Test
	@DisplayName("ROC-134: 내린(hidden) 상품도 소유 기업은 이미 수집된 지표를 계속 본다(FR-048)")
	void hiddenProductStaysReadable() throws Exception {
		Owned owned = ownedProduct();
		UUID consumer = this.data.insertConsumer();
		this.data.view(owned.product(), consumer, IN_PERIOD);
		this.data.purchase(owned.product(), consumer, IN_PERIOD);
		this.data.hide(owned.product(), NOW);

		String body = okBody(metrics(owned));

		assertCore(body, 1, 1, 1, 1);
		assertRange(body, "2026-10-26", "2026-11-08");
	}

	@Test
	@DisplayName("ROC-178: 내린 상품의 운영 기간 끝은 내린 날(KST)이다. 그 뒤 날짜를 요청하면 내린 날까지로 잘리고, 진열 중 상품의 끝은 오늘 그대로다")
	void hiddenProductEndsOnHiddenDay() throws Exception {
		Owned hidden = ownedProduct();
		Owned listed = ownedProduct();
		this.data.view(hidden.product(), this.data.insertConsumer(), Instant.parse("2026-11-04T03:00:00Z"));
		// 내린 날 뒤의 이벤트(정상 경로로는 생기지 않음)는 운영 기간 밖이라 세지 않는다
		this.data.view(hidden.product(), this.data.insertConsumer(), Instant.parse("2026-11-06T03:00:00Z"));
		this.data.view(listed.product(), this.data.insertConsumer(), Instant.parse("2026-11-06T03:00:00Z"));
		// 2026-11-05 10:00 KST
		this.data.hide(hidden.product(), Instant.parse("2026-11-05T01:00:00Z"));

		String whole = okBody(metrics(hidden));
		String wide = okBody(metrics(hidden, "from", "2026-10-20", "to", "2026-11-15"));
		String fromOnly = okBody(metrics(hidden, "from", "2026-11-01"));
		String listedWide = okBody(metrics(listed, "from", "2026-10-20", "to", "2026-11-15"));

		assertRange(whole, "2026-10-26", "2026-11-05");
		assertCore(whole, 1, 0, 1, 0);
		assertRange(wide, "2026-10-26", "2026-11-05");
		assertCore(wide, 1, 0, 1, 0);
		assertRange(fromOnly, "2026-11-01", "2026-11-05");
		assertRange(listedWide, "2026-10-26", "2026-11-08");
		assertCore(listedWide, 1, 0, 1, 0);
	}

	@Test
	@DisplayName("ROC-178: 내린 날 뒤의 날짜만 요청하면 200 데이터 없음(core 0, conversionRate null)이고 range는 요청 기간이다")
	void afterHiddenDayMeansNoData() throws Exception {
		Owned owned = ownedProduct();
		UUID consumer = this.data.insertConsumer();
		this.data.view(owned.product(), consumer, IN_PERIOD);
		this.data.purchase(owned.product(), consumer, IN_PERIOD);
		this.data.view(owned.product(), this.data.insertConsumer(), Instant.parse("2026-11-06T03:00:00Z"));
		this.data.hide(owned.product(), Instant.parse("2026-11-05T01:00:00Z"));

		String after = okBody(metrics(owned, "from", "2026-11-06", "to", "2026-11-08"));

		assertRange(after, "2026-11-06", "2026-11-08");
		assertCore(after, 0, 0, 0, 0);
		assertThat((Object) JsonPath.read(after, "$.conversionRate")).isNull();
		// from만 보내면 끝을 운영 기간 끝(내린 날 11-05)으로 채워 뒤집히므로 진열 중 상품과 같이 400이다
		assertError(metrics(owned, "from", "2026-11-06"), 400, ErrorCode.INVALID_RANGE);
	}

	@ParameterizedTest(name = "[{index}] {0} → {1}")
	@CsvSource({ "2026-11-04T14:59:59Z, 2026-11-04", "2026-11-04T15:00:00Z, 2026-11-05" })
	@DisplayName("ROC-178: 내린 날은 hiddenAt의 KST 날짜다. 2026-11-04T14:59:59Z는 11-04, 15:00:00Z는 11-05")
	void hiddenDayIsKstDate(String hiddenAt, String expectedTo) throws Exception {
		Owned owned = ownedProduct();
		this.data.hide(owned.product(), Instant.parse(hiddenAt));

		assertRange(okBody(metrics(owned)), "2026-10-26", expectedTo);
	}

	// ===== 기간 =====

	@Test
	@DisplayName("ROC-134: 날짜는 KST로 나눈다. 2026-11-01T14:59:59.999999Z는 11-01, 15:00:00Z는 11-02, 10-31T15:00:00Z는 11-01")
	void splitsDaysInKst() throws Exception {
		Owned owned = ownedProduct();
		this.data.view(owned.product(), this.data.insertConsumer(), Instant.parse("2026-10-31T14:59:59Z"));
		this.data.view(owned.product(), this.data.insertConsumer(), Instant.parse("2026-10-31T15:00:00Z"));
		this.data.view(owned.product(), this.data.insertConsumer(), Instant.parse("2026-11-01T14:59:59Z"));
		this.data.view(owned.product(), this.data.insertConsumer(), Instant.parse("2026-11-01T14:59:59.999999Z"));
		this.data.view(owned.product(), this.data.insertConsumer(), Instant.parse("2026-11-01T15:00:00Z"));

		String oct31 = okBody(metrics(owned, "from", "2026-10-31", "to", "2026-10-31"));
		String nov1 = okBody(metrics(owned, "from", "2026-11-01", "to", "2026-11-01"));
		String nov2 = okBody(metrics(owned, "from", "2026-11-02", "to", "2026-11-02"));
		String both = okBody(metrics(owned, "from", "2026-11-01", "to", "2026-11-02"));

		assertThat((Integer) JsonPath.read(oct31, "$.core.views")).isEqualTo(1);
		assertThat((Integer) JsonPath.read(nov1, "$.core.views")).isEqualTo(3);
		assertThat((Integer) JsonPath.read(nov2, "$.core.views")).isEqualTo(1);
		assertThat((Integer) JsonPath.read(both, "$.core.views")).isEqualTo(4);
		assertRange(nov1, "2026-11-01", "2026-11-01");
		assertRange(both, "2026-11-01", "2026-11-02");
	}

	@Test
	@DisplayName("ROC-134: 요청 기간은 운영 기간(진열일 ~ 오늘, KST 날짜)과 겹치는 부분만 세고 range에 그 기간을 돌려준다")
	void clipsToOperatingPeriod() throws Exception {
		Owned owned = ownedProduct();
		// 진열일 전날(10-25 23:00 KST): 운영 기간 밖
		this.data.view(owned.product(), this.data.insertConsumer(), Instant.parse("2026-10-25T14:00:00Z"));
		// 진열일(10-26 01:00 KST)이지만 진열 시각(10:00) 전: 날짜 단위라 센다
		this.data.view(owned.product(), this.data.insertConsumer(), Instant.parse("2026-10-25T16:00:00Z"));
		this.data.view(owned.product(), this.data.insertConsumer(), IN_PERIOD);
		// 오늘(11-08 23:59:59 KST)까지 센다
		this.data.view(owned.product(), this.data.insertConsumer(), Instant.parse("2026-11-08T14:59:59Z"));
		// 내일(11-09 00:00 KST): 운영 기간 밖
		this.data.view(owned.product(), this.data.insertConsumer(), Instant.parse("2026-11-08T15:00:00Z"));

		String wide = okBody(metrics(owned, "from", "2026-10-20", "to", "2026-11-15"));
		String whole = okBody(metrics(owned));

		assertRange(wide, "2026-10-26", "2026-11-08");
		assertThat((Integer) JsonPath.read(wide, "$.core.views")).isEqualTo(3);
		assertRange(whole, "2026-10-26", "2026-11-08");
		assertThat((Integer) JsonPath.read(whole, "$.core.views")).isEqualTo(3);
	}

	@Test
	@DisplayName("ROC-134: from만 보내면 끝은 오늘, to만 보내면 시작은 진열일이다")
	void defaultsOmittedSide() throws Exception {
		Owned owned = ownedProduct();
		this.data.view(owned.product(), this.data.insertConsumer(), IN_PERIOD);
		this.data.view(owned.product(), this.data.insertConsumer(), Instant.parse("2026-11-02T03:00:00Z"));

		String fromOnly = okBody(metrics(owned, "from", "2026-11-01"));
		String toOnly = okBody(metrics(owned, "to", "2026-10-30"));

		assertRange(fromOnly, "2026-11-01", "2026-11-08");
		assertThat((Integer) JsonPath.read(fromOnly, "$.core.views")).isEqualTo(1);
		assertRange(toOnly, "2026-10-26", "2026-10-30");
		assertThat((Integer) JsonPath.read(toOnly, "$.core.views")).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-134: 빈 from·to·unit은 보내지 않은 것과 같다")
	void blankParametersAreOmitted() throws Exception {
		Owned owned = ownedProduct();

		String body = okBody(metrics(owned, "from", "", "to", " ", "unit", ""));

		assertRange(body, "2026-10-26", "2026-11-08");
		assertThat((String) JsonPath.read(body, "$.range.unit")).isEqualTo("day");
	}

	@Test
	@DisplayName("ROC-134: 운영 기간과 겹치는 날이 없으면 200 데이터 없음(core 0, conversionRate null)이고 range는 요청 기간이다")
	void noOverlapMeansNoData() throws Exception {
		Owned owned = ownedProduct();
		UUID consumer = this.data.insertConsumer();
		this.data.view(owned.product(), consumer, IN_PERIOD);
		this.data.purchase(owned.product(), consumer, IN_PERIOD);
		// 운영 기간 밖이지만 요청 기간 안인 이벤트도 세지 않는다
		this.data.view(owned.product(), this.data.insertConsumer(), Instant.parse("2026-10-10T03:00:00Z"));

		String before = okBody(metrics(owned, "from", "2026-10-01", "to", "2026-10-20"));
		String after = okBody(metrics(owned, "from", "2026-11-09", "to", "2026-11-30"));

		assertRange(before, "2026-10-01", "2026-10-20");
		assertCore(before, 0, 0, 0, 0);
		assertThat((Object) JsonPath.read(before, "$.conversionRate")).isNull();
		assertRange(after, "2026-11-09", "2026-11-30");
		assertCore(after, 0, 0, 0, 0);
		assertThat((Object) JsonPath.read(after, "$.conversionRate")).isNull();
		// ROC-138: 운영 기간과 겹치지 않으면 고유 노출자가 0이라 proposed.impression은 키가 남은 채 null이다
		for (String body : List.of(before, after)) {
			assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed")).containsKey("impression");
			assertThat((Object) JsonPath.read(body, "$.proposed.impression")).isNull();
		}
	}

	@ParameterizedTest(name = "[{index}] {0}")
	@ValueSource(strings = { "2026/11/01", "2026-11-1", "2026-02-30", "2026-13-01", "20261101", "abc", "+2026-11-01",
			"2026-11-01T00:00:00Z", "２０２６-11-01" })
	@DisplayName("ROC-134: from·to가 YYYY-MM-DD 날짜가 아니면 400 INVALID_RANGE이고 details.fields에 틀린 항목을 모두 담는다")
	void rejectsMalformedDates(String value) throws Exception {
		Owned owned = ownedProduct();

		MvcResult fromResult = metrics(owned, "from", value);
		MvcResult bothResult = metrics(owned, "from", value, "to", value);

		assertError(fromResult, 400, ErrorCode.INVALID_RANGE);
		assertThat((List<String>) JsonPath.read(body(fromResult), "$.error.details.fields[*].field"))
			.containsExactly("from");
		assertError(bothResult, 400, ErrorCode.INVALID_RANGE);
		assertThat((List<String>) JsonPath.read(body(bothResult), "$.error.details.fields[*].field"))
			.containsExactly("from", "to");
	}

	@Test
	@DisplayName("ROC-134: from이 to보다 늦으면 400 INVALID_RANGE다. 한쪽만 보내 운영 기간 끝·시작으로 채운 뒤 뒤집혀도 같다")
	void rejectsInvertedRange() throws Exception {
		Owned owned = ownedProduct();

		assertError(metrics(owned, "from", "2026-11-05", "to", "2026-11-01"), 400, ErrorCode.INVALID_RANGE);
		// 끝을 오늘(11-08)로 채우면 뒤집힌다
		assertError(metrics(owned, "from", "2026-12-01"), 400, ErrorCode.INVALID_RANGE);
		// 시작을 진열일(10-26)로 채우면 뒤집힌다
		assertError(metrics(owned, "to", "2026-10-20"), 400, ErrorCode.INVALID_RANGE);
		// 하루짜리 기간은 된다
		assertRange(okBody(metrics(owned, "from", "2026-11-01", "to", "2026-11-01")), "2026-11-01", "2026-11-01");
	}

	// ===== unit =====

	@Test
	@DisplayName("ROC-134: unit은 day(기본)·week를 받아 range.unit에 돌려주기만 하고 core 값은 같다")
	void unitIsEchoedOnly() throws Exception {
		Owned owned = ownedProduct();
		UUID consumer = this.data.insertConsumer();
		this.data.view(owned.product(), consumer, IN_PERIOD);
		this.data.purchase(owned.product(), consumer, IN_PERIOD);

		String day = okBody(metrics(owned, "unit", "day"));
		String week = okBody(metrics(owned, "unit", "week"));

		assertThat((String) JsonPath.read(day, "$.range.unit")).isEqualTo("day");
		assertThat((String) JsonPath.read(week, "$.range.unit")).isEqualTo("week");
		assertThat((Object) JsonPath.read(week, "$.core")).isEqualTo(JsonPath.read(day, "$.core"));
		assertThat(rate(week)).isEqualByComparingTo(rate(day));
	}

	@ParameterizedTest(name = "[{index}] {0}")
	@ValueSource(strings = { "month", "DAY", "Week", "days", "1" })
	@DisplayName("ROC-134: unit이 day·week가 아니면 400 INVALID_INPUT(details.fields unit)이다")
	void rejectsUnknownUnit(String unit) throws Exception {
		MvcResult result = metrics(ownedProduct(), "unit", unit);

		assertError(result, 400, ErrorCode.INVALID_INPUT);
		assertThat((List<String>) JsonPath.read(body(result), "$.error.details.fields[*].field"))
			.containsExactly("unit");
	}

	// ===== 권한 =====

	@Test
	@DisplayName("ROC-134: 다른 기업의 상품이면 403 FORBIDDEN_COMPANY이고 응답에 그 상품의 지표·진열 정보가 없다")
	void otherCompanyIsForbidden() throws Exception {
		Owned owned = ownedProduct();
		UUID consumer = this.data.insertConsumer();
		this.data.view(owned.product(), consumer, IN_PERIOD);
		this.data.purchase(owned.product(), consumer, IN_PERIOD);
		UUID otherCompany = this.data.insertCompany();

		MvcResult result = this.mvc.perform(as(get(path(owned.product())), otherCompany, AccountRole.COMPANY))
			.andReturn();

		assertError(result, 403, ErrorCode.FORBIDDEN_COMPANY);
		assertThat(body(result)).doesNotContain("core")
			.doesNotContain("listedAt")
			.doesNotContain(owned.product().name())
			.doesNotContain("2026-10-26");
	}

	@Test
	@DisplayName("ROC-134: 기업과 연결되지 않은 기존 상품(companyId NULL)은 403 FORBIDDEN_COMPANY다")
	void existingProductIsForbidden() throws Exception {
		TestProduct existing = this.data.insertExistingProduct();

		MvcResult result = this.mvc
			.perform(as(get(path(existing)), this.data.insertCompany(), AccountRole.COMPANY))
			.andReturn();

		assertError(result, 403, ErrorCode.FORBIDDEN_COMPANY);
	}

	@Test
	@DisplayName("ROC-134: 없는 상품이면 404 PRODUCT_NOT_FOUND다")
	void unknownProductIsNotFound() throws Exception {
		MvcResult result = this.mvc
			.perform(as(get("/api/v1/company/products/" + UUID.randomUUID() + "/metrics"), this.data.insertCompany(),
					AccountRole.COMPANY))
			.andReturn();

		assertError(result, 404, ErrorCode.PRODUCT_NOT_FOUND);
	}

	@Test
	@DisplayName("ROC-134: 확인 순서는 404 → 403 → 400이다. 남의 상품·없는 상품에는 기간이 틀려도 403·404다")
	void ownershipBeforeRangeValidation() throws Exception {
		Owned owned = ownedProduct();
		UUID otherCompany = this.data.insertCompany();

		assertError(this.mvc
			.perform(as(get(path(owned.product())).param("from", "abc").param("unit", "month"), otherCompany,
					AccountRole.COMPANY))
			.andReturn(), 403, ErrorCode.FORBIDDEN_COMPANY);
		assertError(this.mvc
			.perform(as(get("/api/v1/company/products/" + UUID.randomUUID() + "/metrics").param("from", "abc"),
					otherCompany, AccountRole.COMPANY))
			.andReturn(), 404, ErrorCode.PRODUCT_NOT_FOUND);
	}

	@Test
	@DisplayName("ROC-134: 날짜 오류(INVALID_RANGE)와 unit 오류가 함께 있으면 INVALID_RANGE가 먼저다")
	void rangeErrorBeforeUnitError() throws Exception {
		assertError(metrics(ownedProduct(), "from", "abc", "unit", "month"), 400, ErrorCode.INVALID_RANGE);
	}

	@Test
	@DisplayName("ROC-134: 소비자·운영자는 403 FORBIDDEN, 토큰이 없으면 401 UNAUTHORIZED다")
	void otherRolesAreRejected() throws Exception {
		Owned owned = ownedProduct();

		assertError(this.mvc.perform(as(get(path(owned.product())), UUID.randomUUID(), AccountRole.CONSUMER))
			.andReturn(), 403, ErrorCode.FORBIDDEN);
		assertError(this.mvc.perform(as(get(path(owned.product())), UUID.randomUUID(), AccountRole.OPERATOR))
			.andReturn(), 403, ErrorCode.FORBIDDEN);
		assertError(this.mvc.perform(get(path(owned.product()))).andReturn(), 401, ErrorCode.UNAUTHORIZED);
	}

	@Test
	@DisplayName("ROC-134: 형식이 틀린 productId는 400 INVALID_INPUT이다")
	void malformedProductId() throws Exception {
		MvcResult result = this.mvc
			.perform(as(get("/api/v1/company/products/not-a-uuid/metrics"), this.data.insertCompany(),
					AccountRole.COMPANY))
			.andReturn();

		assertError(result, 400, ErrorCode.INVALID_INPUT);
	}

	// ===== 도우미 =====

	private Owned ownedProduct() {
		UUID companyId = this.data.insertCompany();
		return new Owned(companyId, this.data.insertListedProduct(companyId, LISTED_AT));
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

	/**
	 * 응답 원문의 conversionRate 숫자가 정확히 그 문자열인지 본다. 뒤에 오는 {@code ,}·{@code }}까지 맞춰 0.15를 기대할 때 0.150·0.1500이
	 * 통과하지 않게 한다.
	 */
	private static void assertRawRate(String body, String expected) {
		Matcher matcher = Pattern.compile("\"conversionRate\":([^,}]*)[,}]").matcher(body);
		assertThat(matcher.find()).as(body).isTrue();
		assertThat(matcher.group(1)).isEqualTo(expected);
	}

	/** JSON의 모든 키를 점으로 이은 경로로 모은다(배열 칸은 같은 경로). 예: {@code proposed.impression.viewRate}. */
	private static void collectKeyPaths(Object node, String prefix, List<String> paths) {
		if (node instanceof Map<?, ?> map) {
			map.forEach((key, value) -> {
				String path = prefix.isEmpty() ? String.valueOf(key) : prefix + "." + key;
				paths.add(path);
				collectKeyPaths(value, path, paths);
			});
		}
		else if (node instanceof List<?> list) {
			list.forEach((item) -> collectKeyPaths(item, prefix, paths));
		}
	}

	private static void assertCore(String body, int views, int purchases, int uniqueViewers, int uniqueBuyers) {
		assertThat((Map<String, Object>) JsonPath.read(body, "$.core")).containsExactlyInAnyOrderEntriesOf(
				Map.of("views", views, "purchases", purchases, "uniqueViewers", uniqueViewers, "uniqueBuyers",
						uniqueBuyers, "smallSample", uniqueViewers < SMALL_SAMPLE_VIEWERS));
	}

	private static void assertRange(String body, String from, String to) {
		assertThat((String) JsonPath.read(body, "$.range.from")).isEqualTo(from);
		assertThat((String) JsonPath.read(body, "$.range.to")).isEqualTo(to);
		assertThat((String) JsonPath.read(body, "$.range.timezone")).isEqualTo("Asia/Seoul");
	}

	private static BigDecimal rate(String body) {
		Object rate = JsonPath.read(body, "$.conversionRate");
		assertThat(rate).as("conversionRate").isNotNull();
		return new BigDecimal(rate.toString());
	}

	private static String okBody(MvcResult result) throws Exception {
		String body = body(result);
		assertThat(result.getResponse().getStatus()).as(body).isEqualTo(200);
		return body;
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	private static void assertError(MvcResult result, int status, ErrorCode code) throws Exception {
		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(status);
		String requestId = result.getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(requestId).startsWith("req_");
		String body = body(result);
		assertThat((String) JsonPath.read(body, "$.error.code")).isEqualTo(code.name());
		assertThat((String) JsonPath.read(body, "$.error.message")).isEqualTo(code.message());
		assertThat((String) JsonPath.read(body, "$.error.requestId")).isEqualTo(requestId);
	}

	private record Owned(UUID companyId, TestProduct product) {
	}

}
