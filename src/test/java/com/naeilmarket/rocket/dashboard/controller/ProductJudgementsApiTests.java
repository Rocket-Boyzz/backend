package com.naeilmarket.rocket.dashboard.controller;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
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
 * ROC-138 서버 판정 묶음 {@code proposed}(공통 ADR-029·040 제안, ADR 2026-11-03-dashboard-judgements)를 PostgreSQL 17
 * (Testcontainers)까지 거쳐 확인한다. 기준값은 설정 기본값(소표본 30명, 판정 가능 100명, 1.2배, 수집 점검 10%)이다. 이 판정들의 TC 시나리오는
 * 아직 {@code .feature}에 없다.
 *
 * <p>
 * 진열 시각은 2026-10-22(목) 10:00 KST, 오늘은 2026-11-11(수) 12:00 KST로 시계를 멈춘다. 운영 기간의 주 칸은 10-19 주(10-22~25, 4일),
 * 10-26 주, 11-02 주, 11-09 주(11-09~11, 3일, 끝나지 않은 주)다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class ProductJudgementsApiTests {

	private static final LocalDate OCT_23 = LocalDate.of(2026, 10, 23);

	private static final LocalDate NOV_10 = LocalDate.of(2026, 11, 10);

	private static final Instant LISTED_AT = MetricsTestData.kst(LocalDate.of(2026, 10, 22), LocalTime.of(10, 0));

	private static final Instant NOW = MetricsTestData.kst(LocalDate.of(2026, 11, 11), LocalTime.NOON);

	private static final String RISING_BASIS = "첫 주(2026-10-19 주) 25.0%(18.1~33.4%)보다 마지막 주(2026-11-09 주) 46.7%(38.9~54.6%)의 전환율 95% 구간이 높습니다.";

	/** {@link #rawNumberAfter}에 쓰는 응답 원문 앞부분(정규식). */
	private static final String CONVERSION_LOWER = "\"conversionInterval\":\\{\"lower\":";

	private static final String CONVERSION_UPPER = CONVERSION_LOWER + "[^,]*,\"upper\":";

	private static final String KEY_TARGET_GAP_DIFF = "\"keyTargetGap\":\\{\"first\":\"[^\"]*\",\"second\":\"[^\"]*\",\"diff\":";

	private static final String PREVIOUS_RATE = "\"previous\":\\{\"conversionRate\":";

	private static final String PREVIOUS_VIEW_RATE = PREVIOUS_RATE + "[^,]*,\"uniqueBuyers\":[0-9]+,\"uniqueViewers\":[0-9]+,\"viewRate\":";

	private static final String IMPRESSION_VIEW_RATE = "\"impression\":\\{\"uniqueImpressed\":[0-9]+,\"viewRate\":";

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

	@Test
	@DisplayName("ROC-138: proposed는 구간·직전 칸·노출·표본·핵심 타깃·판정 카드 3장을 frontend 이름으로 싣는다(주 단위, 상승)")
	void proposedShapeWeekly() throws Exception {
		Owned owned = ownedProduct();
		insertRisingScenario(owned.product());

		String body = okBody(metrics(owned, "unit", "week"));

		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed")).containsOnlyKeys("conversionInterval",
				"previous", "impression", "pricePosition", "categoryBaseline", "sample", "trendIntervals", "segmentIntervals",
				"segmentRatios", "keyTargetGroups", "keyTargetGap", "judgements", "priceSurvey");
		// 이 시나리오의 상품은 대분류 카테고리·중량 없음이라 가격 위치를 낼 수 없다(ProductPricePositionApiTests)
		assertThat((Object) JsonPath.read(body, "$.proposed.pricePosition")).isNull();
		// 전체 100/270
		assertThat(rawNumberAfter(body, CONVERSION_LOWER)).isEqualTo("0.315");
		assertThat(rawNumberAfter(body, CONVERSION_UPPER)).isEqualTo("0.429");
		assertThat((List<String>) JsonPath.read(body, "$.proposed.trendIntervals[*].period"))
			.containsExactly("2026-10-19", "2026-10-26", "2026-11-02", "2026-11-09");
		assertThat(rawNumberAfter(body, "\"period\":\"2026-10-19\",\"lower\":")).isEqualTo("0.181");
		assertThat(rawNumberAfter(body, "\"period\":\"2026-11-09\",\"lower\":[^,]*,\"upper\":")).isEqualTo("0.546");
		assertThat((Object) JsonPath.read(body, "$.proposed.trendIntervals[1].lower")).isNull();
		assertThat((List<String>) JsonPath.read(body, "$.proposed.segmentIntervals[*].group"))
			.containsExactly("10대", "20대", "30대", "40대", "50대+", "여", "남");
		assertThat((Object) JsonPath.read(body, "$.proposed.segmentIntervals[0].lower")).isNull();
		assertThat(rawNumberAfter(body, "\"group\":\"30대\",\"lower\":")).isEqualTo("0.682");
		assertThat((List<String>) JsonPath.read(body, "$.proposed.keyTargetGroups")).containsExactly("30대", "30대·여");

		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed.sample")).isEqualTo(Map.of("judgement",
				Map.of("code", "judgeable", "tone", "positive", "label", "판정 가능"), "label", "표본 판정 가능 (100명 이상)",
				"shortLabel", "판정 가능"));
		// 주 단위의 직전 칸 = 11-02 주(조회 0명)
		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed.previous")).containsOnlyKeys("conversionRate",
				"uniqueBuyers", "uniqueViewers", "viewRate");
		assertThat((Integer) JsonPath.read(body, "$.proposed.previous.uniqueViewers")).isZero();
		assertThat(rawNumberAfter(body, PREVIOUS_RATE)).isEqualTo("null");
		assertThat((Object) JsonPath.read(body, "$.proposed.previous.viewRate")).isNull();
		// 노출 500명, 조회 270명
		assertThat((Integer) JsonPath.read(body, "$.proposed.impression.uniqueImpressed")).isEqualTo(500);
		assertThat(rawNumberAfter(body, IMPRESSION_VIEW_RATE)).isEqualTo("0.54");

		assertThat((List<String>) JsonPath.read(body, "$.proposed.judgements[*].key")).containsExactly("sample",
				"category", "trend", "target", "price");
		assertThat((List<String>) JsonPath.read(body, "$.proposed.judgements[*].label")).containsExactly("표본 충분도",
				"카테고리 대비 반응", "기간 추이", "핵심 타깃", "가격 검토 방향");
		// 이 시나리오의 상품은 대분류 카테고리라 카테고리 비교가 없고, 카테고리·가격 카드는 판정 보류다(ProductCategoryBaselineApiTests)
		assertThat((Object) JsonPath.read(body, "$.proposed.categoryBaseline")).isNull();
		assertThat((String) JsonPath.read(body, "$.proposed.judgements[1].judgement.code")).isEqualTo("insufficient");
		assertThat((String) JsonPath.read(body, "$.proposed.judgements[4].judgement.code")).isEqualTo("insufficient");
		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed.judgements[2]")).isEqualTo(Map.of("key",
				"trend", "label", "기간 추이", "judgement", Map.of("code", "rising", "tone", "positive", "label", "상승"),
				"basis", RISING_BASIS));
		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed.judgements[3].judgement"))
			.isEqualTo(Map.of("code", "candidates", "tone", "positive", "label", "후보 2개"));
		assertThat((String) JsonPath.read(body, "$.proposed.judgements[3].basis"))
			.isEqualTo("30대, 30대·여: 조회자 30명 이상, 전체 전환율 대비 1.2배 이상, 95% 구간 하한이 전체 전환율(37.0%)보다 높습니다."
					+ " 상위 두 후보의 전환율 차이가 기준 1%p 미만이라 근소합니다.");
		// 30대와 30대·여는 60명 중 48명(0.8)으로 같다(동률). 차이 0, 근소다
		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed.keyTargetGap"))
			.containsOnlyKeys("first", "second", "diff", "code");
		assertThat((String) JsonPath.read(body, "$.proposed.keyTargetGap.first")).isEqualTo("30대");
		assertThat((String) JsonPath.read(body, "$.proposed.keyTargetGap.second")).isEqualTo("30대·여");
		assertThat(rawNumberAfter(body, KEY_TARGET_GAP_DIFF)).isEqualTo("0");
		assertThat((String) JsonPath.read(body, "$.proposed.keyTargetGap.code")).isEqualTo("close");
		assertThat((String) JsonPath.read(body, "$.proposed.judgements[0].basis"))
			.isEqualTo("고른 기간의 고유 조회자 270명입니다. 30명 미만은 판정 보류, 30명 이상 100명 미만은 예비, 100명 이상은 판정 가능입니다.");
	}

	@Test
	@DisplayName("ROC-212: segmentRatios는 세 축 17칸을 연령대 → 성별 → 교차 순서로 싣고, 배수는 지수 표기 없는 숫자이며 값이 없는 칸은 null이다")
	void segmentRatiosCoverSeventeenCells() throws Exception {
		Owned owned = ownedProduct();
		insertRisingScenario(owned.product());

		String body = okBody(metrics(owned, "unit", "week"));

		assertThat((List<String>) JsonPath.read(body, "$.proposed.segmentRatios[*].group")).containsExactly("10대", "20대",
				"30대", "40대", "50대+", "여", "남", "10대·여", "10대·남", "20대·여", "20대·남", "30대·여", "30대·남", "40대·여",
				"40대·남", "50대+·여", "50대+·남");
		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed.segmentRatios[0]")).containsOnlyKeys("group",
				"ratio");
		// 손계산(전체 270명 중 100명 구매). 배수 = 고객군 구매자 × 270 ÷ (고객군 조회자 × 100)
		// 20대 52/210: 14040 ÷ 21000 = 0.668 → 0.67 / 30대 48/60: 12960 ÷ 6000 = 2.16
		// 여 78/180: 21060 ÷ 18000 = 1.17 / 남 22/90: 5940 ÷ 9000 = 0.66
		// 20대·여 30/120: 8100 ÷ 12000 = 0.675 → 올림 0.68 / 20대·남 22/90 = 0.66 / 30대·여 48/60 = 2.16
		assertThat(rawNumberAfter(body, ratioOf("20대"))).isEqualTo("0.67");
		assertThat(rawNumberAfter(body, ratioOf("30대"))).isEqualTo("2.16");
		assertThat(rawNumberAfter(body, ratioOf("여"))).isEqualTo("1.17");
		assertThat(rawNumberAfter(body, ratioOf("남"))).isEqualTo("0.66");
		assertThat(rawNumberAfter(body, ratioOf("20대·여"))).isEqualTo("0.68");
		assertThat(rawNumberAfter(body, ratioOf("20대·남"))).isEqualTo("0.66");
		assertThat(rawNumberAfter(body, ratioOf("30대·여"))).isEqualTo("2.16");
		// 조회자 0명 칸은 키를 남기고 null이다
		assertThat(rawNumberAfter(body, ratioOf("10대"))).isEqualTo("null");
		assertThat(rawNumberAfter(body, ratioOf("50대+·남"))).isEqualTo("null");
		assertThat(body).doesNotContainPattern(":-?[0-9.]+[eE][+-]?[0-9]");
	}

	@Test
	@DisplayName("ROC-212: 핵심 타깃 후보가 0개·1개이거나 데이터가 없으면 keyTargetGap은 null이다(키는 남는다). 데이터 없음이면 segmentRatios는 빈 배열이다")
	void keyTargetGapIsNullWithoutTwoCandidates() throws Exception {
		// 후보 0개: 모두 20대·여 한 곳이라 전체와 전환율이 같다(1배)
		Owned none = ownedProduct();
		viewAndBuy(none.product(), 120, 30, OCT_23, AgeGroup.TWENTIES, Gender.FEMALE);
		Owned noData = ownedProduct();
		// 후보 1개: 전체 100명 중 30명(0.3). 여자 50명 중 30명(0.6)만 후보이고, 여자는 20대·30대 25명씩이라 연령대·교차 칸은 소표본이다.
		// 20대 남자 50명은 구매가 없고, 20대는 75명 중 15명(0.2)이라 후보가 아니다
		Owned single = ownedProduct();
		viewAndBuy(single.product(), 25, 15, OCT_23, AgeGroup.TWENTIES, Gender.FEMALE);
		viewAndBuy(single.product(), 25, 15, OCT_23, AgeGroup.THIRTIES, Gender.FEMALE);
		viewAndBuy(single.product(), 50, 0, OCT_23, AgeGroup.TWENTIES, Gender.MALE);

		String noneBody = okBody(metrics(none, "unit", "week"));
		String noDataBody = okBody(metrics(noData, "unit", "week"));
		String singleBody = okBody(metrics(single, "unit", "week"));

		assertThat((List<String>) JsonPath.read(noneBody, "$.proposed.keyTargetGroups")).isEmpty();
		assertThat((Object) JsonPath.read(noneBody, "$.proposed.keyTargetGap")).isNull();
		assertThat((Map<String, Object>) JsonPath.read(noneBody, "$.proposed")).containsKey("keyTargetGap");
		assertThat((List<Object>) JsonPath.read(noDataBody, "$.proposed.segmentRatios")).isEmpty();
		assertThat((Object) JsonPath.read(noDataBody, "$.proposed.keyTargetGap")).isNull();
		assertThat((List<String>) JsonPath.read(singleBody, "$.proposed.keyTargetGroups")).containsExactly("여");
		assertThat((Object) JsonPath.read(singleBody, "$.proposed.keyTargetGap")).isNull();
		assertThat((String) JsonPath.read(singleBody, "$.proposed.judgements[3].basis")).doesNotContain("1·2위");
		// 손계산(전체 30/100). 여 30/50: 30 × 100 ÷ (50 × 30) = 2
		assertThat(rawNumberAfter(singleBody, ratioOf("여"))).isEqualTo("2");
	}

	@Test
	@DisplayName("ROC-138: unit=day여도 기간 추이 판정은 주 칸(첫 주·마지막 주)으로 하고, 구간·직전 칸은 날짜 칸이다")
	void dayUnitJudgesTrendByWeeks() throws Exception {
		Owned owned = ownedProduct();
		insertRisingScenario(owned.product());

		String daily = okBody(metrics(owned, "unit", "day"));
		String weekly = okBody(metrics(owned, "unit", "week"));

		assertThat((List<Object>) JsonPath.read(daily, "$.trend")).hasSize(21);
		assertThat((List<Object>) JsonPath.read(daily, "$.proposed.trendIntervals")).hasSize(21);
		assertThat((Map<String, Object>) JsonPath.read(daily, "$.proposed.judgements[2]"))
			.isEqualTo(JsonPath.read(weekly, "$.proposed.judgements[2]"));
		assertThat((String) JsonPath.read(daily, "$.proposed.judgements[2].basis")).isEqualTo(RISING_BASIS);
		// 일 단위의 직전 칸 = 11-10(마지막 칸 11-11의 전날)
		assertThat((Integer) JsonPath.read(daily, "$.proposed.previous.uniqueViewers")).isEqualTo(150);
		assertThat((Integer) JsonPath.read(daily, "$.proposed.previous.uniqueBuyers")).isEqualTo(70);
		assertThat(rawNumberAfter(daily, PREVIOUS_RATE)).isEqualTo("0.467");
	}

	@Test
	@DisplayName("ROC-138: 기간 경계에 일부만 걸친 첫 주·마지막 주(각 1일)도 그대로 비교한다")
	void partialWeeksAreCompared() throws Exception {
		Owned owned = ownedProduct();
		viewAndBuy(owned.product(), 120, 30, LocalDate.of(2026, 10, 25), AgeGroup.TWENTIES, Gender.FEMALE);
		viewAndBuy(owned.product(), 150, 70, LocalDate.of(2026, 11, 2), AgeGroup.TWENTIES, Gender.FEMALE);

		String body = okBody(metrics(owned, "from", "2026-10-25", "to", "2026-11-02", "unit", "day"));

		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed.judgements[2].judgement"))
			.isEqualTo(Map.of("code", "rising", "tone", "positive", "label", "상승"));
		assertThat((String) JsonPath.read(body, "$.proposed.judgements[2].basis")).isEqualTo(
				"첫 주(2026-10-19 주) 25.0%(18.1~33.4%)보다 마지막 주(2026-11-02 주) 46.7%(38.9~54.6%)의 전환율 95% 구간이 높습니다.");
	}

	@Test
	@DisplayName("ROC-138: 고른 기간이 한 주 안이면 비교 불가, 첫 주·마지막 주가 소표본이면 판정 보류다")
	void notComparableAndInsufficientTrend() throws Exception {
		Owned oneWeek = ownedProduct();
		viewAndBuy(oneWeek.product(), 40, 10, NOV_10, AgeGroup.TWENTIES, Gender.FEMALE);
		Owned small = ownedProduct();
		viewAndBuy(small.product(), 10, 2, OCT_23, AgeGroup.TWENTIES, Gender.FEMALE);
		viewAndBuy(small.product(), 10, 5, NOV_10, AgeGroup.TWENTIES, Gender.FEMALE);

		String oneWeekBody = okBody(metrics(oneWeek, "from", "2026-11-09", "to", "2026-11-11"));
		String smallBody = okBody(metrics(small, "unit", "week"));

		assertThat((String) JsonPath.read(oneWeekBody, "$.proposed.judgements[2].judgement.code"))
			.isEqualTo("not_comparable");
		assertThat((String) JsonPath.read(smallBody, "$.proposed.judgements[2].judgement.code"))
			.isEqualTo("insufficient");
		// 상품 전체 20명: 표본 판정 보류, 핵심 타깃 판정 보류
		assertThat((Map<String, Object>) JsonPath.read(smallBody, "$.proposed.sample.judgement"))
			.isEqualTo(Map.of("code", "insufficient", "tone", "caution", "label", "판정 보류"));
		assertThat((String) JsonPath.read(smallBody, "$.proposed.judgements[3].basis"))
			.isEqualTo("고른 기간의 고유 조회자가 30명 미만이라 고객군 결론을 내리지 않습니다.");
		assertThat((List<String>) JsonPath.read(smallBody, "$.proposed.keyTargetGroups")).isEmpty();
	}

	@Test
	@DisplayName("ROC-138: 데이터 없음이면 proposed는 객체이고 구간·직전 칸 null, 배열은 비고, 세 판정은 판정 보류다. 기존 필드 모양은 그대로다")
	void noDataShape() throws Exception {
		Owned none = ownedProduct();
		Owned impressionsOnly = ownedProduct();
		this.data.events(impressionsOnly.product(), this.data.insertConsumers(3), "impression", kst(OCT_23, 12));

		for (String body : List.of(okBody(metrics(none)), okBody(metrics(impressionsOnly, "unit", "week")),
				okBody(metrics(none, "from", "2026-10-01", "to", "2026-10-20")))) {
			assertThat((List<Object>) JsonPath.read(body, "$.trend")).as(body).isEmpty();
			assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed")).containsKey("conversionInterval")
				.containsKey("previous");
			assertThat((Object) JsonPath.read(body, "$.proposed.conversionInterval")).isNull();
			assertThat((Object) JsonPath.read(body, "$.proposed.previous")).isNull();
			for (String array : List.of("trendIntervals", "segmentIntervals", "keyTargetGroups")) {
				assertThat((List<Object>) JsonPath.read(body, "$.proposed." + array)).as(array).isEmpty();
			}
			assertThat((List<String>) JsonPath.read(body, "$.proposed.judgements[*].judgement.code"))
				.containsExactly("insufficient", "insufficient", "insufficient", "insufficient", "insufficient");
			assertThat((String) JsonPath.read(body, "$.proposed.sample.judgement.code")).isEqualTo("insufficient");
		}
		// 노출만 있으면 데이터 없음이지만 고유 노출자는 센다(조회 0명이라 조회율 0)
		String impressionsBody = okBody(metrics(impressionsOnly));
		assertThat((Integer) JsonPath.read(impressionsBody, "$.proposed.impression.uniqueImpressed")).isEqualTo(3);
		assertThat(rawNumberAfter(impressionsBody, IMPRESSION_VIEW_RATE)).isEqualTo("0");
		// 고유 노출자 0명이면 impression 자체가 null이다(키는 남는다)
		String noneBody = okBody(metrics(none));
		assertThat((Map<String, Object>) JsonPath.read(noneBody, "$.proposed")).containsKey("impression");
		assertThat((Object) JsonPath.read(noneBody, "$.proposed.impression")).isNull();
	}

	@Test
	@DisplayName("ROC-138: 노출 대비 조회율 = 노출과 조회가 모두 있는 소비자 ÷ 고유 노출자. 노출이 없으면 impression이 null이고, 고른 기간 밖의 노출은 세지 않는다")
	void impressionViewRate() throws Exception {
		Owned noImpression = ownedProduct();
		viewAndBuy(noImpression.product(), 40, 0, OCT_23, AgeGroup.TWENTIES, Gender.FEMALE);
		Owned allImpressed = ownedProduct();
		List<UUID> viewers = viewAndBuy(allImpressed.product(), 40, 0, OCT_23, AgeGroup.TWENTIES, Gender.FEMALE);
		this.data.events(allImpressed.product(), viewers, "impression", kst(OCT_23, 11));

		String noImpressionBody = okBody(metrics(noImpression));
		String allImpressedBody = okBody(metrics(allImpressed, "from", "2026-10-23", "to", "2026-10-23"));
		// 고른 기간 밖(10-23)의 노출은 세지 않는다
		String outsideBody = okBody(metrics(allImpressed, "from", "2026-10-24", "to", "2026-11-11"));

		assertThat((Object) JsonPath.read(noImpressionBody, "$.proposed.impression")).isNull();
		assertThat((Integer) JsonPath.read(allImpressedBody, "$.proposed.impression.uniqueImpressed")).isEqualTo(40);
		assertThat(rawNumberAfter(allImpressedBody, IMPRESSION_VIEW_RATE)).isEqualTo("1");
		assertThat((Object) JsonPath.read(outsideBody, "$.proposed.impression")).isNull();
	}

	@Test
	@DisplayName("ROC-138: 노출 없이 조회만 한 소비자는 노출 대비 조회율의 분자에서 뺀다(노출 20명 중 10명 조회, 노출 없는 조회 30명 → 0.5)")
	void impressionViewRateExcludesViewersWithoutImpression() throws Exception {
		Owned owned = ownedProduct();
		List<UUID> impressed = this.data.insertConsumers(20, AgeGroup.TWENTIES, Gender.FEMALE);
		this.data.events(owned.product(), impressed, "impression", kst(OCT_23, 11));
		this.data.events(owned.product(), impressed.subList(0, 10), "product_view", kst(OCT_23, 12));
		this.data.events(owned.product(), this.data.insertConsumers(30, AgeGroup.TWENTIES, Gender.FEMALE),
				"product_view", kst(OCT_23, 12));

		String body = okBody(metrics(owned));

		// core의 고유 조회자는 40명이지만 노출 대비 조회율은 0~1이다
		assertThat((Integer) JsonPath.read(body, "$.core.uniqueViewers")).isEqualTo(40);
		assertThat((Integer) JsonPath.read(body, "$.proposed.impression.uniqueImpressed")).isEqualTo(20);
		assertThat(rawNumberAfter(body, IMPRESSION_VIEW_RATE)).isEqualTo("0.5");
	}

	@Test
	@DisplayName("ROC-138: 노출·조회 순서는 보지 않고, 노출은 있는데 조회가 고른 기간 밖이면 분자에서 뺀다")
	void impressionViewRateIgnoresOrderAndNeedsViewInPeriod() throws Exception {
		Owned owned = ownedProduct();
		// 조회 뒤에 노출한 10명
		List<UUID> viewedFirst = this.data.insertConsumers(10, AgeGroup.TWENTIES, Gender.FEMALE);
		this.data.events(owned.product(), viewedFirst, "product_view", kst(OCT_23, 12));
		this.data.events(owned.product(), viewedFirst, "impression", kst(OCT_23, 14));
		// 노출은 기간 안인데 조회는 기간 밖(11-10)인 20명
		List<UUID> viewedLater = this.data.insertConsumers(20, AgeGroup.TWENTIES, Gender.FEMALE);
		this.data.events(owned.product(), viewedLater, "impression", kst(OCT_23, 11));
		this.data.events(owned.product(), viewedLater, "product_view", kst(NOV_10, 12));

		String body = okBody(metrics(owned, "from", "2026-10-23", "to", "2026-10-23"));

		assertThat((Integer) JsonPath.read(body, "$.proposed.impression.uniqueImpressed")).isEqualTo(30);
		assertThat(rawNumberAfter(body, IMPRESSION_VIEW_RATE)).isEqualTo("0.333");
	}

	@Test
	@DisplayName("ROC-138: 추이 칸이 1개면 previous는 null이다")
	void previousIsNullWithOneCell() throws Exception {
		Owned owned = ownedProduct();
		viewAndBuy(owned.product(), 40, 10, OCT_23, AgeGroup.TWENTIES, Gender.FEMALE);

		String body = okBody(metrics(owned, "from", "2026-10-23", "to", "2026-10-23"));

		assertThat((List<Object>) JsonPath.read(body, "$.trend")).hasSize(1);
		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed")).containsKey("previous");
		assertThat((Object) JsonPath.read(body, "$.proposed.previous")).isNull();
		assertThat((List<Object>) JsonPath.read(body, "$.proposed.trendIntervals")).hasSize(1);
	}

	@Test
	@DisplayName("ROC-138: 일 단위 previous.viewRate는 직전 날짜 칸 안에서 노출과 조회가 모두 있는 소비자 ÷ 그 칸의 고유 노출자다(칸 밖 노출·조회, 노출 없는 조회는 세지 않는다)")
	void previousViewRateDaily() throws Exception {
		Owned owned = ownedProduct();
		LocalDate nov9 = LocalDate.of(2026, 11, 9);
		LocalDate nov11 = LocalDate.of(2026, 11, 11);
		// 직전 칸 = 11-10(마지막 칸 11-11의 전날)
		// 노출과 조회가 모두 있는 10명(분자·분모)
		List<UUID> both = this.data.insertConsumers(10);
		this.data.events(owned.product(), both, "impression", kst(NOV_10, 11));
		this.data.events(owned.product(), both, "product_view", kst(NOV_10, 12));
		// 노출만 10명(분모)
		this.data.events(owned.product(), this.data.insertConsumers(10), "impression", kst(NOV_10, 11));
		// 노출 없이 조회만 10명(분자에서도 분모에서도 뺀다)
		this.data.events(owned.product(), this.data.insertConsumers(10), "product_view", kst(NOV_10, 12));
		// 노출은 전날(칸 밖), 조회는 칸 안인 5명(분모에 없고 분자에서도 뺀다)
		List<UUID> impressedBefore = this.data.insertConsumers(5);
		this.data.events(owned.product(), impressedBefore, "impression", kst(nov9, 11));
		this.data.events(owned.product(), impressedBefore, "product_view", kst(NOV_10, 12));
		// 노출은 칸 안, 조회는 다음 날(칸 밖)인 5명(분모에만 센다)
		List<UUID> viewedAfter = this.data.insertConsumers(5);
		this.data.events(owned.product(), viewedAfter, "impression", kst(NOV_10, 11));
		this.data.events(owned.product(), viewedAfter, "product_view", kst(nov11, 12));

		String body = okBody(metrics(owned, "unit", "day"));

		assertThat((Integer) JsonPath.read(body, "$.proposed.previous.uniqueViewers")).isEqualTo(25);
		// 직전 칸: 분자 10 ÷ 분모 25(10 + 10 + 5)
		assertThat(rawNumberAfter(body, PREVIOUS_VIEW_RATE)).isEqualTo("0.4");
		// 기간 전체: 분자 20(10 + 칸 밖 노출 5 + 칸 밖 조회 5) ÷ 분모 30. previous 값과 따로 센다
		assertThat((Integer) JsonPath.read(body, "$.proposed.impression.uniqueImpressed")).isEqualTo(30);
		assertThat(rawNumberAfter(body, IMPRESSION_VIEW_RATE)).isEqualTo("0.667");
	}

	@Test
	@DisplayName("ROC-138: 주 단위 previous.viewRate는 기간 시작에 잘린 직전 주의 실제 범위(10-28~11-01)로 센다")
	void previousViewRateWeeklyClippedAtRangeStart() throws Exception {
		Owned owned = ownedProduct();
		LocalDate oct27 = LocalDate.of(2026, 10, 27);
		LocalDate oct28 = LocalDate.of(2026, 10, 28);
		LocalDate oct29 = LocalDate.of(2026, 10, 29);
		LocalDate oct31 = LocalDate.of(2026, 10, 31);
		LocalDate nov2 = LocalDate.of(2026, 11, 2);
		LocalDate nov3 = LocalDate.of(2026, 11, 3);
		// 고른 기간 10-28 ~ 11-03의 주 칸: 10-26 주(10-28~11-01, 5일, 직전 칸)·11-02 주(2일, 마지막 칸)
		List<UUID> both = this.data.insertConsumers(4);
		this.data.events(owned.product(), both, "impression", kst(oct28, 11));
		this.data.events(owned.product(), both, "product_view", kst(oct31, 12));
		// 노출만 4명(분모)
		this.data.events(owned.product(), this.data.insertConsumers(4), "impression", kst(oct31, 11));
		// 기간 시작 전(10-27) 노출 + 칸 안 조회 2명: 고른 기간 밖이라 분모에도 분자에도 없다
		List<UUID> impressedBeforeRange = this.data.insertConsumers(2);
		this.data.events(owned.product(), impressedBeforeRange, "impression", kst(oct27, 11));
		this.data.events(owned.product(), impressedBeforeRange, "product_view", kst(oct29, 12));
		// 노출은 마지막 칸(11-02), 조회는 직전 칸 안인 3명: 분모에 없고 분자에서 뺀다
		List<UUID> impressedInLastCell = this.data.insertConsumers(3);
		this.data.events(owned.product(), impressedInLastCell, "impression", kst(nov2, 11));
		this.data.events(owned.product(), impressedInLastCell, "product_view", kst(oct29, 12));
		// 마지막 칸 조회(데이터가 있어야 추이가 나온다)
		this.data.events(owned.product(), this.data.insertConsumers(5), "product_view", kst(nov3, 12));

		String body = okBody(metrics(owned, "from", "2026-10-28", "to", "2026-11-03", "unit", "week"));

		assertThat((List<String>) JsonPath.read(body, "$.trend[*].period")).containsExactly("2026-10-26", "2026-11-02");
		assertThat((List<Integer>) JsonPath.read(body, "$.trend[*].days")).containsExactly(5, 2);
		assertThat((Integer) JsonPath.read(body, "$.proposed.previous.uniqueViewers")).isEqualTo(9);
		// 분자 4 ÷ 분모 8
		assertThat(rawNumberAfter(body, PREVIOUS_VIEW_RATE)).isEqualTo("0.5");
	}

	@Test
	@DisplayName("ROC-138: 직전 칸의 고유 노출자가 0명이면 previous.viewRate만 null이고 다른 previous 값은 그대로다. 노출만 있고 조회가 없으면 0이다")
	void previousViewRateNullWithoutImpressionsAndZeroWithoutViews() throws Exception {
		Owned noImpression = ownedProduct();
		viewAndBuy(noImpression.product(), 40, 10, NOV_10, AgeGroup.TWENTIES, Gender.FEMALE);
		// 마지막 칸(11-11)에 노출만 있다: 직전 칸의 노출로 세지 않는다
		this.data.events(noImpression.product(), this.data.insertConsumers(3), "impression",
				kst(LocalDate.of(2026, 11, 11), 11));
		Owned impressionsOnly = ownedProduct();
		viewAndBuy(impressionsOnly.product(), 40, 10, LocalDate.of(2026, 11, 11), AgeGroup.TWENTIES, Gender.FEMALE);
		this.data.events(impressionsOnly.product(), this.data.insertConsumers(3), "impression", kst(NOV_10, 11));

		String noImpressionBody = okBody(metrics(noImpression, "unit", "day"));
		String impressionsOnlyBody = okBody(metrics(impressionsOnly, "unit", "day"));

		assertThat((Integer) JsonPath.read(noImpressionBody, "$.proposed.previous.uniqueViewers")).isEqualTo(40);
		assertThat((Integer) JsonPath.read(noImpressionBody, "$.proposed.previous.uniqueBuyers")).isEqualTo(10);
		assertThat(rawNumberAfter(noImpressionBody, PREVIOUS_RATE)).isEqualTo("0.25");
		assertThat((Object) JsonPath.read(noImpressionBody, "$.proposed.previous.viewRate")).isNull();
		assertThat((Integer) JsonPath.read(impressionsOnlyBody, "$.proposed.previous.uniqueViewers")).isZero();
		assertThat(rawNumberAfter(impressionsOnlyBody, PREVIOUS_VIEW_RATE)).isEqualTo("0");
	}

	@Test
	@DisplayName("ROC-138: previous.viewRate를 채워도 trend 칸의 필드와 core·impression 값은 그대로다")
	void previousViewRateKeepsOtherFields() throws Exception {
		Owned owned = ownedProduct();
		List<UUID> both = this.data.insertConsumers(10);
		this.data.events(owned.product(), both, "impression", kst(NOV_10, 11));
		this.data.events(owned.product(), both, "product_view", kst(NOV_10, 12));
		this.data.purchases(owned.product(), both.subList(0, 4), kst(NOV_10, 13));

		String body = okBody(metrics(owned, "unit", "day"));

		// 칸 21개(10-22 ~ 11-11): trend[19]가 11-10(직전 칸), trend[18]이 11-09(이벤트 없는 칸)
		assertThat((List<Object>) JsonPath.read(body, "$.trend")).hasSize(21);
		Map<String, Object> eventDay = JsonPath.read(body, "$.trend[19]");
		assertThat(eventDay).containsOnlyKeys("period", "days", "views", "purchases", "uniqueViewers", "uniqueBuyers",
				"conversionRate", "smallSample");
		// 10명 조회·4명 구매(같은 날 13:00, 전환 기간 안) → 전환한 조회자 4명, 전환율 0.4, 30명 미만이라 소표본
		assertThat(eventDay).containsEntry("period", "2026-11-10")
			.containsEntry("days", 1)
			.containsEntry("views", 10)
			.containsEntry("purchases", 4)
			.containsEntry("uniqueViewers", 10)
			.containsEntry("uniqueBuyers", 4)
			.containsEntry("smallSample", true);
		assertThat(((Number) eventDay.get("conversionRate")).doubleValue()).isEqualTo(0.4);
		Map<String, Object> emptyDay = JsonPath.read(body, "$.trend[18]");
		assertThat(emptyDay).containsEntry("period", "2026-11-09")
			.containsEntry("views", 0)
			.containsEntry("purchases", 0)
			.containsEntry("uniqueViewers", 0)
			.containsEntry("uniqueBuyers", 0)
			.containsEntry("conversionRate", null)
			.containsEntry("smallSample", true);
		// 기간 전체 core·conversionRate도 같은 값이다
		assertThat((Map<String, Object>) JsonPath.read(body, "$.core")).containsEntry("views", 10)
			.containsEntry("purchases", 4)
			.containsEntry("uniqueViewers", 10)
			.containsEntry("uniqueBuyers", 4)
			.containsEntry("smallSample", true);
		assertThat(JsonPath.<Number>read(body, "$.conversionRate").doubleValue()).isEqualTo(0.4);
		// 노출 10명 모두 조회 → impression은 기간 전체 값 그대로
		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed.impression"))
			.containsOnlyKeys("uniqueImpressed", "viewRate");
		assertThat((Integer) JsonPath.read(body, "$.proposed.impression.uniqueImpressed")).isEqualTo(10);
		assertThat(rawNumberAfter(body, IMPRESSION_VIEW_RATE)).isEqualTo("1");
		// previous: 다른 필드는 trend[19] 값 그대로이고 viewRate만 채워진다
		assertThat((Integer) JsonPath.read(body, "$.proposed.previous.uniqueViewers")).isEqualTo(10);
		assertThat((Integer) JsonPath.read(body, "$.proposed.previous.uniqueBuyers")).isEqualTo(4);
		assertThat(rawNumberAfter(body, PREVIOUS_RATE)).isEqualTo("0.4");
		assertThat(rawNumberAfter(body, PREVIOUS_VIEW_RATE)).isEqualTo("1");
	}

	@Test
	@DisplayName("ROC-138: 조회 없는 구매 비율이 10%를 넘으면 WARN 로그(상품 ID·기간·비율·건수만)를 남기고, 정확히 10%면 남기지 않는다")
	void collectionCheckWarnLog(CapturedOutput output) throws Exception {
		Owned over = ownedProduct();
		viewAndBuy(over.product(), 8, 8, OCT_23, AgeGroup.TWENTIES, Gender.FEMALE);
		List<UUID> buyersWithoutView = this.data.insertConsumers(2);
		this.data.purchases(over.product(), buyersWithoutView, kst(OCT_23, 15));
		Owned exact = ownedProduct();
		viewAndBuy(exact.product(), 9, 9, OCT_23, AgeGroup.TWENTIES, Gender.FEMALE);
		this.data.purchases(exact.product(), this.data.insertConsumers(1), kst(OCT_23, 15));

		String overBody = okBody(metrics(over));
		okBody(metrics(exact));

		String warn = output.getOut()
			.lines()
			.filter((line) -> line.contains("productId=" + over.product().id()))
			.findFirst()
			.orElseThrow(() -> new AssertionError("수집 점검 로그가 없다: " + over.product().id()));
		assertThat(warn).contains("WARN", "수집 점검", "from=2026-10-22", "to=2026-11-11", "ratio=0.2",
				"buyersWithoutView=2");
		for (UUID consumer : buyersWithoutView) {
			assertThat(output.getOut()).doesNotContain(consumer.toString());
		}
		assertThat(output.getOut()).doesNotContain("productId=" + exact.product().id());
		// 응답에는 넣지 않는다
		assertThat(overBody).doesNotContain("buyersWithoutView");
	}

	// ===== 도우미 =====

	/**
	 * 상승 시나리오: 10-23(첫 주) 20대·여 120명 조회·30명 구매, 11-10(마지막 주) 20대·남 90명 조회·22명 구매와 30대·여 60명 조회·48명 구매.
	 * 전체 270명·100명(0.37). 노출은 조회자 270명과 조회하지 않은 230명(500명).
	 */
	private void insertRisingScenario(TestProduct product) {
		List<UUID> first = viewAndBuy(product, 120, 30, OCT_23, AgeGroup.TWENTIES, Gender.FEMALE);
		List<UUID> men = viewAndBuy(product, 90, 22, NOV_10, AgeGroup.TWENTIES, Gender.MALE);
		List<UUID> thirties = viewAndBuy(product, 60, 48, NOV_10, AgeGroup.THIRTIES, Gender.FEMALE);
		this.data.events(product, first, "impression", kst(OCT_23, 11));
		this.data.events(product, men, "impression", kst(NOV_10, 11));
		this.data.events(product, thirties, "impression", kst(NOV_10, 11));
		this.data.events(product, this.data.insertConsumers(230), "impression", kst(NOV_10, 11));
	}

	/** 그 날 12:00 KST에 그 고객군 소비자 viewers명이 조회하고, 그중 buyers명이 13:00에 구매한다. */
	private List<UUID> viewAndBuy(TestProduct product, int viewers, int buyers, LocalDate date, AgeGroup ageGroup,
			Gender gender) {
		List<UUID> consumers = this.data.insertConsumers(viewers, ageGroup, gender);
		this.data.events(product, consumers, "product_view", kst(date, 12));
		if (buyers > 0) {
			this.data.purchases(product, consumers.subList(0, buyers), kst(date, 13));
		}
		return consumers;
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

	/**
	 * 응답 원문에서 {@code prefixRegex}(정규식) 바로 뒤에 오는 숫자의 원문. 숫자로 읽지 않고 원문을 보므로 0.54를 기대할 때 0.540·0.5400이
	 * 통과하지 않는다(기존 {@code ProductMetricsApiTests.assertRawRate}와 같은 방식). 앞부분은 응답에서 한 번만 나와야 한다.
	 */
	private static String rawNumberAfter(String body, String prefixRegex) {
		Matcher matcher = Pattern.compile(prefixRegex + "([^,}\\]]*)[,}\\]]").matcher(body);
		assertThat(matcher.find()).as(prefixRegex + " / " + body).isTrue();
		String value = matcher.group(1);
		assertThat(matcher.find()).as("한 번만 나와야 한다: " + prefixRegex).isFalse();
		return value;
	}

	/** {@code segmentRatios}에서 그 고객군의 {@code ratio} 값 앞부분(응답 원문 정규식). */
	private static String ratioOf(String group) {
		return "\"group\":\"" + Pattern.quote(group) + "\",\"ratio\":";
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
