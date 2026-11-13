package com.naeilmarket.rocket.bdd;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import io.cucumber.datatable.DataTable;
import io.cucumber.java.After;
import io.cucumber.java.ParameterType;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.consumer.entity.AgeGroup;
import com.naeilmarket.rocket.consumer.entity.Gender;
import com.naeilmarket.rocket.dashboard.MetricsTestData;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;
import com.naeilmarket.rocket.dashboard.service.MetricsUnit;
import com.naeilmarket.rocket.support.MutableClock;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * 대시보드 지표(features/dashboard.feature) 문장의 연결 코드. 지표 API는 {@code GET /company/products/{productId}/metrics}다(ROC-134).
 *
 * <ul>
 * <li>기업(K)·상품(A)·소비자(C1) 이름은 시나리오 안에서만 쓰는 별칭이다. 행은 시나리오마다 새로 넣는다.</li>
 * <li>이벤트는 {@link MetricsTestData}로 {@code behaviorEvent}에 직접 넣는다. 발생 시각은 진열 다음 날 정오(KST)로, 운영 기간 안이다.
 * 예외: "조회한 날·구매한 날" 표는 그 날짜의 조회 10:00·구매 15:00(KST)이고, {@code {instant}}로 시각을 쓴 문장은 그 시각 그대로다.</li>
 * <li>문장에 "오늘"이 없어, 진열일로부터 13일 뒤(운영 2주째)를 오늘로 두고 시계를 멈춘다. 운영 기간 끝(오늘)이 테스트를 실행한 날에 따라
 * 바뀌지 않게 하려는 것이다. "오늘이 ~이고"가 있으면 그 날 정오(KST)로 다시 멈춘다. 시나리오가 끝나면 시계를 되돌린다.</li>
 * <li>전환율 문장은 퍼센트("15%")로 말하고 응답은 0~1 비율이다. 응답 비율 × 100을 퍼센트 값과 비교한다(지표 정의 초안 6절, 15% =
 * 0.15 = 0.150).</li>
 * <li>비율로 쓴 전환율({@code {rate}}, "0.123")은 응답 숫자의 원문과 글자 그대로 비교한다. 끝의 0을 지우기로 했으므로(ROC-134) 0.150은
 * 0.15와 다르다. {@code {rate}}는 숫자만 받는다. "null"은 별도 문장("전환율은 null이다")과 추이 표의 전환율 칸에서만 쓴다.</li>
 * <li>추이(ROC-135)는 같은 API의 {@code trend}다. "일별·주별 추이를 조회하면"은 {@code unit=day}·{@code week}를 각각 요청해 두 응답을
 * 보관하고, 칸은 {@code period}(일 단위는 그 날짜, 주 단위는 그 주 월요일)로 찾는다. 없는 칸을 찾으면 실패한다.</li>
 * <li>고객군(ROC-136)은 같은 API의 {@code segments} 객체다. "연령대"·"성별"·"연령대×성별"은 {@code ageGroup}·{@code gender}·
 * {@code ageGroupGender} 배열이고, 칸은 {@code group}(예: 30대, 여, 30대·여)으로 찾는다. 소비자의 연령대·성별은 이벤트 행에 기록 시점 값으로
 * 들어간다({@link MetricsTestData}).</li>
 * </ul>
 */
public class DashboardSteps {

	private static final String COMPANY_PRODUCTS = "/api/v1/company/products";

	private static final LocalTime LISTED_TIME = LocalTime.of(10, 0);

	private static final LocalTime NOON = LocalTime.NOON;

	private static final int OPERATING_DAYS_SO_FAR = 13;

	/**
	 * "조회한 날"·"구매한 날" 표(TC-DASH-008)는 날짜만 있어 KST 시각을 정한다. 조회는 10:00, 구매는 15:00이다.
	 * <ul>
	 * <li>같은 날 조회하고 산 행(C4·C6)은 구매가 첫 조회 이후여야 전환이라 구매를 조회 뒤에 둔다.</li>
	 * <li>두 시각 모두 KST 자정에서 멀어 날짜·주 칸이 바뀌지 않는다(UTC로도 같은 날 01:00·06:00).</li>
	 * <li>표에서 첫 조회부터 구매까지 가장 긴 간격은 5일 5시간(C6, 10-30 조회 → 11-04 구매)이라 전환 기간 7일(168시간) 경계와도 멀다.</li>
	 * </ul>
	 */
	private static final LocalTime TABLE_VIEW_TIME = LocalTime.of(10, 0);

	private static final LocalTime TABLE_PURCHASE_TIME = LocalTime.of(15, 0);

	/** "다음 이벤트가 저장돼 있고" 표 머리글: 소비자별 이벤트 종류와 횟수(TC-DASH-003). */
	private static final List<String> EVENT_COUNT_COLUMNS = List.of("소비자", "이벤트 종류", "횟수");

	/** "다음 이벤트가 저장돼 있고" 표 머리글: 소비자별 조회한 날과 구매한 날(TC-DASH-008). */
	private static final List<String> VIEW_PURCHASE_DAY_COLUMNS = List.of("소비자", "조회한 날", "구매한 날");

	/** "주별 추이는 다음과 같다" 표 머리글. 응답 칸의 period·uniqueViewers·uniqueBuyers·conversionRate·purchases와 짝이다. */
	private static final List<String> WEEKLY_TREND_COLUMNS = List.of("주 시작일", "고유 조회자", "전환한 조회자", "전환율",
			"가상 구매 수");

	/** 응답 {@code segments} 객체의 세 축(연령대·성별·연령대×성별, 지표 정의 초안 4절). */
	private static final List<String> SEGMENT_AXES = List.of("ageGroup", "gender", "ageGroupGender");

	/** 문장의 고객군 목록("10대·20대·…")을 나누는 가운데 점(U+00B7). 교차 칸 이름의 점과 같은 글자다. */
	private static final String SEGMENT_NAME_SEPARATOR = "\u00B7";

	/**
	 * 소수를 {@link BigDecimal}로 읽어 응답 원문의 자릿수(끝의 0까지)를 남긴다. JsonPath 기본 파서는 double로 읽어 0.750과 0.75를 구분하지
	 * 못한다.
	 */
	private static final JsonMapper DECIMAL_JSON = JsonMapper.builder()
		.enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
		.build();

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private MutableClock clock;

	private final Map<String, UUID> companies = new HashMap<>();

	private final Map<String, TestProduct> products = new HashMap<>();

	/** 상품 별칭별 진열일(KST). "오늘이 ~이고"가 진열일보다 앞이 아닌지 볼 때 쓴다. */
	private final Map<String, LocalDate> listedDates = new HashMap<>();

	private final Map<String, UUID> consumers = new HashMap<>();

	/** "그중 ~명" 문장이 가리키는 고유 조회자와 고유 구매자(앞 문장이 만든 순서). */
	private final List<UUID> viewers = new ArrayList<>();

	private final List<UUID> buyers = new ArrayList<>();

	/** 지금까지 넣은 구매 이벤트 수. "가상 구매 이벤트는 모두 N건이다"가 모자란 만큼 더한다. */
	private int purchaseEvents;

	/** 별칭 없는 문장("그중 ~명")이 가리키는 상품: 마지막으로 이벤트를 넣은 상품. */
	private TestProduct currentProduct;

	private Instant eventTime;

	private MvcResult result;

	/** "대시보드를 조회하면"을 부른 기업 별칭과 상품. 같은 조건을 다른 단위로 다시 볼 때 쓴다. */
	private String readerCompany;

	private TestProduct readProduct;

	/** "일별·주별 추이를 조회하면"의 단위별 응답. */
	private final Map<MetricsUnit, MvcResult> trendResults = new EnumMap<>(MetricsUnit.class);

	/** "조회 이벤트 N건이 ~에 발생했고"로 넣은 조회 수. "그 조회는 ~에 포함된다"가 칸의 views와 비교한다. */
	private int timedViews;

	@After
	public void resetClock() {
		this.clock.reset();
	}

	@Given("기업 {word}의 상품 {word}가 {date}부터 진열 중이다")
	public void productListedSince(String company, String product, LocalDate listedDate) {
		MetricsTestData data = data();
		UUID companyId = this.companies.computeIfAbsent(company, (alias) -> data.insertCompany());
		this.products.put(product,
				data.insertListedProduct(companyId, MetricsTestData.kst(listedDate, LISTED_TIME)));
		this.listedDates.put(product, listedDate);
		this.eventTime = MetricsTestData.kst(listedDate.plusDays(1), NOON);
		this.clock.fixAt(MetricsTestData.kst(listedDate.plusDays(OPERATING_DAYS_SO_FAR), NOON));
	}

	/** 운영 기간 끝(진열 중이면 오늘)을 정하려고 그 날 정오(KST)로 시계를 멈춘다. 배경의 진열일보다 앞이면 문장끼리 맞지 않아 실패한다. */
	@Given("오늘이 {date}이고")
	public void today(LocalDate today) {
		assertThat(this.listedDates).as("배경이 진열한 상품").isNotEmpty();
		this.listedDates
			.forEach((product, listed) -> assertThat(today).as("상품 " + product + "의 진열일 이후").isAfterOrEqualTo(listed));
		this.clock.fixAt(MetricsTestData.kst(today, NOON));
	}

	/**
	 * 같은 문장에 표가 두 모양이라 머리글로 고른다. 소비자·이벤트 종류·횟수(TC-DASH-003)는 배경의 발생 시각에 그 횟수만큼 넣고, 소비자·조회한 날·구매한
	 * 날(TC-DASH-008)은 그 날짜에 넣는다. 다른 머리글이면 실패한다.
	 */
	@Given("상품 {word}에 다음 이벤트가 저장돼 있고")
	public void eventsStored(String product, DataTable table) {
		TestProduct target = product(product);
		List<String> header = table.row(0);
		if (EVENT_COUNT_COLUMNS.equals(header)) {
			storeEventCounts(target, table);
			return;
		}
		if (VIEW_PURCHASE_DAY_COLUMNS.equals(header)) {
			storeViewAndPurchaseDays(target, table);
			return;
		}
		throw new AssertionError("모르는 이벤트 표 머리글: " + header);
	}

	/** 소비자가 처음 나온 별칭이어야 "처음" 조회다. 새 소비자를 만들고 그 시각에 조회 1건을 넣는다. */
	@Given("소비자 {word}이 {instant}에 상품 {word}를 처음 조회했고")
	public void firstViewedAt(String consumer, Instant viewedAt, String product) {
		assertThat(this.consumers).as("앞 문장에 나온 소비자").doesNotContainKey(consumer);
		TestProduct target = product(product);
		UUID consumerId = data().insertConsumer();
		this.consumers.put(consumer, consumerId);
		data().view(target, consumerId, viewedAt);
		this.currentProduct = target;
	}

	@Given("{word}이 {instant}에 상품 {word}를 가상 구매했고")
	public void purchasedAt(String consumer, Instant purchasedAt, String product) {
		TestProduct target = product(product);
		data().purchase(target, consumer(consumer), purchasedAt);
		this.purchaseEvents++;
		this.currentProduct = target;
	}

	/** 소비자와 조회 이벤트는 배치로 넣는다(TC-DASH-004 사사오입 표본이 2000명이다). */
	@Given("상품 {word}의 고유 조회자가 {int}명이고")
	public void uniqueViewers(String product, int count) {
		TestProduct target = product(product);
		List<UUID> consumerIds = data().insertConsumers(count);
		assertThat(consumerIds).as("새로 만든 소비자").hasSize(count);
		data().events(target, consumerIds, "product_view", this.eventTime);
		this.currentProduct = target;
		this.viewers.addAll(consumerIds);
	}

	@Given("그중 {int}명이 가상 구매를 했고")
	public void someViewersPurchased(int count) {
		assertThat(this.viewers).as("앞 문장이 만든 고유 조회자").hasSizeGreaterThanOrEqualTo(count);
		List<UUID> purchasers = List.copyOf(this.viewers.subList(0, count));
		data().purchases(this.currentProduct, purchasers, this.eventTime);
		this.purchaseEvents += purchasers.size();
		this.buyers.addAll(purchasers);
	}

	/** 앞 문장에서 이미 1번씩 샀으므로 모자란 횟수만 더한다. */
	@Given("그중 {int}명은 가상 구매를 {int}번 했다")
	public void someBuyersPurchasedRepeatedly(int count, int times) {
		assertThat(this.buyers).as("앞 문장이 만든 고유 구매자").hasSizeGreaterThanOrEqualTo(count);
		for (UUID consumerId : this.buyers.subList(0, count)) {
			for (int i = 1; i < times; i++) {
				insertEvent(this.currentProduct, consumerId, "virtual_purchase");
			}
		}
	}

	/** 앞 문장의 구매자가 돌아가며 다시 사서 구매 이벤트 합계를 맞춘다. 고유 구매자는 늘지 않는다. */
	@Given("가상 구매 이벤트는 모두 {int}건이다")
	public void purchaseEventsTotal(int total) {
		assertThat(this.buyers).as("앞 문장이 만든 고유 구매자").isNotEmpty();
		assertThat(total).as("이미 넣은 구매 이벤트 수 이상").isGreaterThanOrEqualTo(this.purchaseEvents);
		int extra = total - this.purchaseEvents;
		for (int i = 0; i < extra; i++) {
			insertEvent(this.currentProduct, this.buyers.get(i % this.buyers.size()), "virtual_purchase");
		}
	}

	/**
	 * 장바구니 담기를 조회도 구매도 하지 않은 새 소비자들이 1건씩 한다. 구현이 cart_add를 조회나 구매로 세면 고유 조회자·구매자가 늘어 전환율이
	 * 달라지게 하려는 것이다.
	 */
	@Given("장바구니 담기 이벤트가 {int}건 있다")
	public void cartAddEvents(int count) {
		assertThat(this.currentProduct).as("앞 문장이 이벤트를 넣은 상품").isNotNull();
		for (int i = 0; i < count; i++) {
			insertEvent(this.currentProduct, data().insertConsumer(), "cart_add");
		}
	}

	/** 이벤트를 넣지 않는다. 같은 DB를 쓰는 다른 테스트가 이 상품에 넣은 것이 없는지만 확인한다(상품은 배경이 새로 만든다). */
	@Given("상품 {word}에 조회·가상 구매 이벤트가 없고")
	public void noViewOrPurchaseEvents(String product) {
		TestProduct target = product(product);
		assertThat(data().countViewsAndPurchases(target)).as("상품 " + product + "의 조회·구매 이벤트").isZero();
		this.currentProduct = target;
	}

	/**
	 * 문장의 두 고객군(연령대·성별)을 뺀 나머지 연령대×성별 고객군마다 소비자 한 명이 배경의 발생 시각에 한 번 조회한다. 두 고객군이 같으면
	 * 문장이 뜻하는 "두 칸"이 아니므로 실패한다.
	 */
	/**
	 * TC-DASH-010: 소표본 판정 대상(상품 전체·추이 주 칸·연령대×성별 고객군)의 고유 조회자를 n명 넣는다(ROC-137). 상품 전체는 기본 연령대·성별
	 * 소비자가 배경 다음 날에 조회하고, 주 칸은 그 주 화요일 정오(KST), 고객군은 그 연령대·성별 소비자가 배경 다음 날에 조회한다.
	 */
	@Given("상품 {word}의 {smallSampleTarget}의 고유 조회자가 {int}명이고")
	public void smallSampleTargetViewers(String product, SmallSampleTarget target, int count) {
		TestProduct targetProduct = product(product);
		Instant viewedAt = (target.week() != null) ? MetricsTestData.kst(target.week().plusDays(1), NOON) : this.eventTime;
		for (int i = 0; i < count; i++) {
			UUID consumerId = (target.profile() != null)
					? data().insertConsumer(target.profile().ageGroup(), target.profile().gender())
					: data().insertConsumer();
			data().view(targetProduct, consumerId, viewedAt);
			this.viewers.add(consumerId);
		}
		this.currentProduct = targetProduct;
	}

	@Given("상품 {word}의 고유 조회자 중 {consumerProfile}과 {consumerProfile}이 한 명도 없고")
	public void viewersExceptProfiles(String product, ConsumerProfile first, ConsumerProfile second) {
		assertThat(first).as("조회자가 없는 두 고객군").isNotEqualTo(second);
		TestProduct target = product(product);
		for (AgeGroup ageGroup : AgeGroup.values()) {
			for (Gender gender : Gender.values()) {
				ConsumerProfile profile = new ConsumerProfile(ageGroup, gender);
				if (profile.equals(first) || profile.equals(second)) {
					continue;
				}
				UUID consumerId = data().insertConsumer(ageGroup, gender);
				data().view(target, consumerId, this.eventTime);
				this.viewers.add(consumerId);
			}
		}
		this.currentProduct = target;
	}

	/** 소비자는 조회마다 새로 만든다. 발생 시각은 문장의 시각(오프셋 포함) 그대로다. */
	@Given("상품 {word}의 조회 이벤트 {int}건이 {instant}에 발생했고")
	public void viewsOccurredAt(String product, int count, Instant occurredAt) {
		TestProduct target = product(product);
		for (int i = 0; i < count; i++) {
			data().view(target, data().insertConsumer(), occurredAt);
		}
		this.currentProduct = target;
		this.timedViews += count;
	}

	@When("기업 {word}가 상품 {word}의 대시보드를 조회하면")
	public void companyReadsDashboard(String company, String product) throws Exception {
		this.readerCompany = company;
		this.readProduct = product(product);
		this.result = requestMetrics(company, this.readProduct);
	}

	@When("기업 {word}가 상품 {word}의 일별·주별 추이를 조회하면")
	public void companyReadsDailyAndWeeklyTrend(String company, String product) throws Exception {
		TestProduct target = product(product);
		for (MetricsUnit unit : MetricsUnit.values()) {
			this.trendResults.put(unit, requestMetrics(company, target, "unit", unit.value()));
		}
	}

	/** 문장에 상품이 없어 앞 문장(이벤트·운영 기간)이 가리킨 상품을 조회한다. */
	@When("기업 {word}가 {date}부터 {date}까지의 {trendUnit} 추이를 조회하면")
	public void companyReadsTrendBetween(String company, LocalDate from, LocalDate to, MetricsUnit unit)
			throws Exception {
		assertThat(this.currentProduct).as("앞 문장이 가리킨 상품").isNotNull();
		this.result = requestMetrics(company, this.currentProduct, "from", from.toString(), "to", to.toString(), "unit",
				unit.value());
	}

	/** 기간을 보내지 않아 운영 기간(진열일 ~ 오늘) 전체를 그 단위로 나눈 추이다. */
	@When("기업 {word}가 상품 {word}의 {trendUnit} 추이를 조회하면")
	public void companyReadsTrend(String company, String product, MetricsUnit unit) throws Exception {
		this.result = requestMetrics(company, product(product), "unit", unit.value());
	}

	/** 추이 단위 낱말. 일별은 {@code day}, 주별은 {@code week}. 다른 낱말은 문장에 맞지 않는다. */
	@ParameterType("일별|주별")
	public MetricsUnit trendUnit(String word) {
		return "주별".equals(word) ? MetricsUnit.WEEK : MetricsUnit.DAY;
	}

	/**
	 * "연령대"·"성별"·"연령대×성별"(응답 {@code segments}의 {@code ageGroup}·{@code gender}·{@code ageGroupGender}). 다른 낱말은 문장에
	 * 맞지 않는다.
	 */
	@ParameterType("연령대×성별|연령대|성별")
	public String segmentAxis(String word) {
		return switch (word) {
			case "연령대×성별" -> "ageGroupGender";
			case "연령대" -> "ageGroup";
			default -> "gender";
		};
	}

	/** "30대 여성"처럼 쓴 소비자의 연령대·성별. 연령대는 5구간 저장값({@link AgeGroup#label()}), 성별은 남성·여성만 받는다. */
	@ParameterType("(10대|20대|30대|40대|50대\\+) (남성|여성)")
	public ConsumerProfile consumerProfile(String ageGroup, String gender) {
		AgeGroup parsedAgeGroup = AgeGroup.fromLabel(ageGroup)
			.orElseThrow(() -> new AssertionError("모르는 연령대: " + ageGroup));
		return new ConsumerProfile(parsedAgeGroup, "남성".equals(gender) ? Gender.MALE : Gender.FEMALE);
	}

	/** "30대·여"처럼 쓴 연령대×성별 고객군 이름(가운데 점 U+00B7). 응답 {@code group}과 글자 그대로 비교한다. */
	@ParameterType("(?:10대|20대|30대|40대|50대\\+)\u00B7(?:여|남)")
	public String crossSegment(String group) {
		return group;
	}

	@Then("조회 수는 {int}이고 고유 조회자 수는 {int}이다")
	public void viewCounts(int views, int uniqueViewers) throws Exception {
		assertThat(core("views")).isEqualTo(views);
		assertThat(core("uniqueViewers")).isEqualTo(uniqueViewers);
	}

	@Then("가상 구매 수는 {int}이고 고유 가상 구매자 수는 {int}다")
	public void purchaseCounts(int purchases, int uniqueBuyers) throws Exception {
		assertThat(core("purchases")).isEqualTo(purchases);
		assertThat(core("uniqueBuyers")).isEqualTo(uniqueBuyers);
	}

	@Then("가상 구매 수는 {int}다")
	public void purchaseCount(int purchases) throws Exception {
		assertThat(core("purchases")).isEqualTo(purchases);
	}

	@Then("가상 구매 전환율은 {int}%다")
	public void conversionRatePercent(int percent) throws Exception {
		Object rate = JsonPath.read(okBody(), "$.conversionRate");
		assertThat(rate).as("conversionRate").isNotNull();
		BigDecimal actualPercent = new BigDecimal(rate.toString()).movePointRight(2);
		assertThat(actualPercent).isEqualByComparingTo(BigDecimal.valueOf(percent));
	}

	/** 응답 원문 숫자와 글자 그대로 비교한다. 끝의 0은 지우므로(ROC-134) 0.15를 기대할 때 0.150은 실패한다. */
	@Then("가상 구매 전환율은 {rate}이다")
	public void conversionRate(String expected) throws Exception {
		assertConversionRate(expected);
	}

	/** 기간 전체 값은 {@code core}와 최상위 {@code conversionRate}다(추이 칸의 "전환한 조회자"와 뜻이 다르다). */
	@Then("기간 전체의 고유 조회자는 {int}명, 고유 가상 구매자는 {int}명, 전환율은 {rate}이다")
	public void periodTotals(int uniqueViewers, int uniqueBuyers, String rate) throws Exception {
		assertThat(core("uniqueViewers")).as("core.uniqueViewers").isEqualTo(uniqueViewers);
		assertThat(core("uniqueBuyers")).as("core.uniqueBuyers").isEqualTo(uniqueBuyers);
		assertConversionRate(rate);
	}

	/**
	 * 앞 문장의 주별 응답 {@code trend} 칸을 표와 순서·개수까지 같게 비교한다. 열은 주 시작일 = {@code period}, 고유 조회자 =
	 * {@code uniqueViewers}, 전환한 조회자 = {@code uniqueBuyers}, 전환율 = {@code conversionRate}(원문), 가상 구매 수 =
	 * {@code purchases}다. 머리글이 다르거나 값이 형식에 맞지 않으면 실패한다.
	 */
	@Then("주별 추이는 다음과 같다")
	public void weeklyTrendIs(DataTable table) throws Exception {
		assertThat(table.row(0)).as("표 머리글").isEqualTo(WEEKLY_TREND_COLUMNS);
		List<TrendRow> expected = new ArrayList<>();
		for (Map<String, String> row : table.asMaps()) {
			expected.add(new TrendRow(LocalDate.parse(row.get("주 시작일")).toString(),
					Long.parseLong(row.get("고유 조회자")), Long.parseLong(row.get("전환한 조회자")),
					expectedRate(row.get("전환율")), Long.parseLong(row.get("가상 구매 수"))));
		}
		assertThat(trendRows(weeklyBody())).isEqualTo(expected);
	}

	@Then("{date} 주의 전환한 조회자는 {int}명이다")
	public void weeklyConvertedViewers(LocalDate weekStart, int expected) throws Exception {
		List<Integer> values = JsonPath.read(weeklyBody(),
				"$.trend[?(@.period == '" + weekStart + "')].uniqueBuyers");
		assertThat(values).as("주별 추이의 " + weekStart + " 칸").hasSize(1);
		assertThat(values.get(0)).as(weekStart + " 주의 uniqueBuyers(전환한 조회자)").isEqualTo(expected);
	}

	/** 키가 있고 값이 null이어야 한다. 0으로 채우거나 키를 빼면 실패한다. */
	@Then("가상 구매 전환율은 null이다")
	public void conversionRateNull() throws Exception {
		Map<String, Object> body = decimalJson(okBody());
		assertThat(body).as("응답 키").containsKey("conversionRate");
		assertThat(body.get("conversionRate")).as("conversionRate").isNull();
	}

	@Then("조회 수·가상 구매 수·고유 조회자 수·고유 가상 구매자 수는 모두 {int}이다")
	public void allCoreCounts(int expected) throws Exception {
		for (String key : List.of("views", "purchases", "uniqueViewers", "uniqueBuyers")) {
			assertThat(core(key)).as("core." + key).isEqualTo(expected);
		}
	}

	/**
	 * 대시보드 응답의 {@code trend}는 요청한 단위 하나뿐이라, 앞 문장과 같은 기업·상품으로 일·주 단위를 각각 다시 요청해 빈 배열인지 본다. 고객군
	 * 목록은 {@code segments} 객체(ROC-136)이고, 데이터 없음이면 객체 모양은 그대로 두고 세 배열({@code ageGroup}·{@code gender}·
	 * {@code ageGroupGender})만 빈다. 키가 없거나, 객체가 아니거나, 세 키 중 하나라도 없거나 배열이 아니면 빈 목록으로 치지 않고 실패한다.
	 */
	@Then("일별·주별 추이와 고객군 목록은 비어 있다")
	public void trendsAndSegmentsEmpty() throws Exception {
		assertThat(this.readProduct).as("앞 문장이 조회한 상품").isNotNull();
		for (MetricsUnit unit : MetricsUnit.values()) {
			String body = okBody(requestMetrics(this.readerCompany, this.readProduct, "unit", unit.value()));
			List<Object> trend = JsonPath.read(body, "$.trend");
			assertThat(trend).as(unit.value() + " trend: " + body).isEmpty();
		}
		for (Map.Entry<String, List<Object>> axis : segmentAxes(okBody()).entrySet()) {
			assertThat(axis.getValue()).as("segments." + axis.getKey()).isEmpty();
		}
	}

	/** 문장의 고객군 목록({@code ·}로 나눔)이 응답 그 축의 {@code group}과 순서·개수까지 같다. 목록 길이가 문장의 개수와 다르면 실패한다. */
	@Then("{segmentAxis} 고객군은 {word} 순서로 {int}개다")
	public void segmentsInOrder(String axis, String order, int count) throws Exception {
		List<String> expected = List.of(order.split(SEGMENT_NAME_SEPARATOR));
		assertThat(expected).as("문장의 고객군 목록").hasSize(count);
		assertThat(segmentGroups(axis)).as("segments." + axis).containsExactlyElementsOf(expected);
	}

	@Then("{segmentAxis} 고객군은 {int}개다")
	public void segmentCount(String axis, int count) throws Exception {
		assertThat(segmentGroups(axis)).as("segments." + axis).hasSize(count).doesNotHaveDuplicates();
	}

	/**
	 * 두 연령대×성별 칸의 고유 조회자 수와 빈 전환율({@code rate} 키가 있고 null), 소표본({@code smallSample} true)을 본다. 소표본은
	 * ROC-137이 칸에 {@code smallSample}을 더해야 통과한다. 키가 없으면 소표본으로 치지 않고 실패한다.
	 */
	@Then("{crossSegment}과 {crossSegment} 고객군의 고유 조회자는 {int}이고 전환율은 null이고 소표본이다")
	public void emptyCrossSegments(String first, String second, int uniqueViewers) throws Exception {
		for (String group : List.of(first, second)) {
			Map<String, Object> cell = segmentCell("ageGroupGender", group);
			assertThat(count(cell, "uniqueViewers")).as(group + " uniqueViewers").isEqualTo(uniqueViewers);
			assertThat(cell).as(group + " 칸 키").containsKey("rate");
			assertThat(cell.get("rate")).as(group + " rate").isNull();
			assertThat(cell).as(group + " 칸의 소표본 smallSample(ROC-137)").containsKey("smallSample");
			assertThat(cell.get("smallSample")).as(group + " smallSample").isEqualTo(Boolean.TRUE);
		}
	}

	/**
	 * TC-DASH-010: 앞 문장(대시보드 조회)의 그 대상 {@code smallSample}. 상품 전체는 {@code core}, 고객군은
	 * {@code segments.ageGroupGender}의 그 칸, 주 칸은 같은 기업·상품을 주 단위로 다시 조회한 {@code trend}의 그 주 칸을 본다.
	 */
	@Then("그 {smallSampleTarget}의 소표본 여부는 {yesNo}이다")
	public void smallSampleOf(SmallSampleTarget target, boolean expected) throws Exception {
		Object actual;
		if (target.profile() != null) {
			actual = segmentCell("ageGroupGender", target.group()).get("smallSample");
		}
		else if (target.week() != null) {
			String body = okBody(requestMetrics(this.readerCompany, this.readProduct, "unit", MetricsUnit.WEEK.value()));
			List<Object> found = JsonPath.read(body, "$.trend[?(@.period == '" + target.week() + "')].smallSample");
			assertThat(found).as(target.week() + " 주 칸: " + body).hasSize(1);
			actual = found.get(0);
		}
		else {
			actual = JsonPath.read(okBody(), "$.core.smallSample");
		}
		assertThat(actual).as(target.label() + " smallSample").isEqualTo(expected);
	}

	/** TC-DASH-010의 소표본 판정 대상: "상품 전체", "2026-10-26 주"(그 주 월요일), "30대·여 고객군". */
	@ParameterType("상품 전체|\\d{4}-\\d{2}-\\d{2} 주|(?:10대|20대|30대|40대|50대\\+)·(?:여|남) 고객군")
	public SmallSampleTarget smallSampleTarget(String label) {
		if ("상품 전체".equals(label)) {
			return new SmallSampleTarget(label, null, null, null);
		}
		if (label.endsWith(" 주")) {
			LocalDate monday = LocalDate.parse(label.substring(0, label.length() - " 주".length()));
			assertThat(monday.getDayOfWeek()).as(label + "은 월요일이어야 한다").isEqualTo(DayOfWeek.MONDAY);
			return new SmallSampleTarget(label, monday, null, null);
		}
		String group = label.substring(0, label.length() - " 고객군".length());
		String[] parts = group.split("·");
		AgeGroup ageGroup = AgeGroup.fromLabel(parts[0]).orElseThrow(() -> new AssertionError("모르는 연령대: " + parts[0]));
		Gender gender = "남".equals(parts[1]) ? Gender.MALE : Gender.FEMALE;
		return new SmallSampleTarget(label, null, new ConsumerProfile(ageGroup, gender), group);
	}

	/** "예"·"아니오". */
	@ParameterType("예|아니오")
	public boolean yesNo(String value) {
		return "예".equals(value);
	}

	@Then("그 조회는 {date} 일별 값과 {date} 주별 값에 포함된다")
	public void viewsFallInDayAndWeek(LocalDate day, LocalDate weekStart) throws Exception {
		assertThat(this.timedViews).as("앞 문장이 넣은 조회 수").isPositive();
		assertThat(trendViews(MetricsUnit.DAY, day)).as("일별 " + day + " views").isEqualTo(this.timedViews);
		assertThat(trendViews(MetricsUnit.WEEK, weekStart)).as("주별 " + weekStart + " views")
			.isEqualTo(this.timedViews);
	}

	/** 응답 JSON의 모든 키를 훑어 이름에 cart가 들어간 키(cartAdds·cartAddRate 등)가 없는지 본다. */
	@Then("응답에 장바구니 관련 지표가 없다")
	public void noCartMetrics() throws Exception {
		List<String> keys = new ArrayList<>();
		collectKeys(JsonPath.parse(okBody()).json(), keys);
		assertThat(keys).as("응답 키").isNotEmpty();
		assertThat(keys).noneMatch((key) -> key.toLowerCase(Locale.ROOT).contains("cart"));
	}

	private void storeEventCounts(TestProduct product, DataTable table) {
		for (Map<String, String> row : table.asMaps()) {
			UUID consumerId = this.consumers.computeIfAbsent(row.get("소비자"), (alias) -> data().insertConsumer());
			String eventType = row.get("이벤트 종류");
			int count = Integer.parseInt(row.get("횟수"));
			for (int i = 0; i < count; i++) {
				insertEvent(product, consumerId, eventType);
			}
		}
	}

	/** 소비자 별칭마다 새 소비자를 만든다. 같은 별칭이 두 번 나오면 실패한다. 시각은 {@link #TABLE_VIEW_TIME}·{@link #TABLE_PURCHASE_TIME}. */
	private void storeViewAndPurchaseDays(TestProduct product, DataTable table) {
		for (Map<String, String> row : table.asMaps()) {
			String alias = row.get("소비자");
			assertThat(this.consumers).as("앞 행에 나온 소비자").doesNotContainKey(alias);
			UUID consumerId = data().insertConsumer();
			this.consumers.put(alias, consumerId);
			List<LocalDate> viewDays = days(row.get("조회한 날"));
			assertThat(viewDays).as(alias + "의 조회한 날").isNotEmpty();
			for (LocalDate day : viewDays) {
				data().view(product, consumerId, MetricsTestData.kst(day, TABLE_VIEW_TIME));
			}
			for (LocalDate day : days(row.get("구매한 날"))) {
				data().purchase(product, consumerId, MetricsTestData.kst(day, TABLE_PURCHASE_TIME));
				this.purchaseEvents++;
			}
		}
		this.currentProduct = product;
	}

	/** "2026-10-30, 2026-11-04"처럼 쉼표로 나눈 날짜. 빈 칸이면 빈 목록이다. {@code YYYY-MM-DD}가 아니면 실패한다. */
	private static List<LocalDate> days(String cell) {
		if (cell == null || cell.isBlank()) {
			return List.of();
		}
		List<LocalDate> days = new ArrayList<>();
		for (String day : cell.split(",")) {
			days.add(LocalDate.parse(day.strip()));
		}
		return days;
	}

	private void insertEvent(TestProduct product, UUID consumerId, String eventType) {
		this.currentProduct = product;
		if ("virtual_purchase".equals(eventType)) {
			data().purchase(product, consumerId, this.eventTime);
			this.purchaseEvents++;
			return;
		}
		data().event(product, consumerId, eventType, this.eventTime);
	}

	/** 소유 기업 토큰으로 지표 API를 부른다. params는 이름, 값, 이름, 값… 순서. */
	private MvcResult requestMetrics(String company, TestProduct product, String... params) throws Exception {
		String token = this.tokens.issueAccessToken(company(company), AccountRole.COMPANY);
		MockHttpServletRequestBuilder request = get(COMPANY_PRODUCTS + "/" + product.id() + "/metrics")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
		for (int i = 0; i < params.length; i += 2) {
			request.param(params[i], params[i + 1]);
		}
		return this.mvc.perform(request).andReturn();
	}

	/** 그 단위 응답에서 period가 같은 칸의 views. 칸이 없거나 둘 이상이면 실패한다. */
	private int trendViews(MetricsUnit unit, LocalDate period) throws Exception {
		assertThat(this.trendResults).as("일별·주별 추이 응답").containsKey(unit);
		String body = okBody(this.trendResults.get(unit));
		List<Integer> views = JsonPath.read(body, "$.trend[?(@.period == '" + period + "')].views");
		assertThat(views).as(unit.value() + " 추이의 " + period + " 칸: " + body).hasSize(1);
		return views.get(0);
	}

	/** 앞 문장의 응답 본문. 주별로 조회한 응답({@code range.unit = week})이 아니면 실패한다. */
	private String weeklyBody() throws Exception {
		String body = okBody();
		assertThat((String) JsonPath.read(body, "$.range.unit")).as("range.unit").isEqualTo(MetricsUnit.WEEK.value());
		return body;
	}

	private void assertConversionRate(String expected) throws Exception {
		Map<String, Object> body = decimalJson(okBody());
		assertThat(body).as("응답 키").containsKey("conversionRate");
		assertThat(rawRate(body.get("conversionRate"))).as("conversionRate").isEqualTo(expected);
	}

	/** 응답 {@code trend} 칸을 표와 비교할 모양으로 바꾼다. 전환율은 원문 그대로다. */
	@SuppressWarnings("unchecked")
	private static List<TrendRow> trendRows(String body) {
		Object trend = decimalJson(body).get("trend");
		assertThat(trend).as("trend: " + body).isInstanceOf(List.class);
		List<TrendRow> rows = new ArrayList<>();
		for (Map<String, Object> cell : (List<Map<String, Object>>) trend) {
			rows.add(new TrendRow((String) cell.get("period"), count(cell, "uniqueViewers"), count(cell, "uniqueBuyers"),
					rawRate(cell.get("conversionRate")), count(cell, "purchases")));
		}
		return rows;
	}

	private static long count(Map<String, Object> cell, String key) {
		assertThat(cell.get(key)).as(key + ": " + cell).isInstanceOf(Number.class);
		return ((Number) cell.get(key)).longValue();
	}

	/** 표에 쓴 전환율. "null"이면 빈 값, 아니면 비율 숫자여야 한다. */
	private static String expectedRate(String cell) {
		if ("null".equals(cell)) {
			return null;
		}
		assertThat(cell).as("전환율 칸").matches("\\d+(?:\\.\\d+)?");
		return cell;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> decimalJson(String body) {
		return DECIMAL_JSON.readValue(body, Map.class);
	}

	/** {@link #decimalJson}으로 읽은 비율의 원문. 소수는 자릿수 그대로, 정수(1·0)는 그대로, null은 null. */
	private static String rawRate(Object value) {
		if (value == null) {
			return null;
		}
		if (value instanceof BigDecimal decimal) {
			return decimal.toPlainString();
		}
		if (value instanceof Integer || value instanceof Long) {
			return value.toString();
		}
		throw new AssertionError("전환율이 숫자가 아니다: " + value);
	}

	private int core(String key) throws Exception {
		return JsonPath.read(okBody(), "$.core." + key);
	}

	private String okBody() throws Exception {
		return okBody(this.result);
	}

	private static String okBody(MvcResult result) throws Exception {
		assertThat(result).as("앞 문장의 조회 응답").isNotNull();
		String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
		assertThat(result.getResponse().getStatus()).as(body).isEqualTo(200);
		return body;
	}

	/** 모르는 별칭이면 null 토큰을 만들지 않고 여기서 바로 실패한다. */
	private UUID company(String alias) {
		assertThat(this.companies).as("배경이 준비한 기업 " + alias).containsKey(alias);
		return this.companies.get(alias);
	}

	private TestProduct product(String alias) {
		assertThat(this.products).as("배경이 준비한 상품 " + alias).containsKey(alias);
		return this.products.get(alias);
	}

	private UUID consumer(String alias) {
		assertThat(this.consumers).as("앞 문장이 만든 소비자 " + alias).containsKey(alias);
		return this.consumers.get(alias);
	}

	private MetricsTestData data() {
		return new MetricsTestData(this.jdbc);
	}

	/** 앞 문장 응답의 그 축 {@code group} 목록(응답 순서). */
	@SuppressWarnings("unchecked")
	private List<String> segmentGroups(String axis) throws Exception {
		List<String> groups = new ArrayList<>();
		for (Object cell : segmentAxes(okBody()).get(axis)) {
			assertThat(cell).as("segments." + axis + " 칸").isInstanceOf(Map.class);
			groups.add((String) ((Map<String, Object>) cell).get("group"));
		}
		return groups;
	}

	/** 앞 문장 응답의 그 축에서 {@code group}이 같은 칸. 없거나 둘 이상이면 실패한다. */
	@SuppressWarnings("unchecked")
	private Map<String, Object> segmentCell(String axis, String group) throws Exception {
		List<Map<String, Object>> found = new ArrayList<>();
		for (Object cell : segmentAxes(okBody()).get(axis)) {
			if (cell instanceof Map<?, ?> map && group.equals(map.get("group"))) {
				found.add((Map<String, Object>) map);
			}
		}
		assertThat(found).as("segments." + axis + "의 " + group + " 칸").hasSize(1);
		return found.get(0);
	}

	/**
	 * 응답 {@code segments} 객체의 세 축 배열을 {@link #SEGMENT_AXES} 순서로 꺼낸다. 소수는 {@link #decimalJson}으로 읽어 원문 자릿수를 남긴다.
	 * {@code segments} 키가 없거나 객체가 아니거나, 축 키가 없거나 배열이 아니면 실패한다.
	 */
	@SuppressWarnings("unchecked")
	private static Map<String, List<Object>> segmentAxes(String body) {
		Map<String, Object> root = decimalJson(body);
		assertThat(root).as("응답 키: " + body).containsKey("segments");
		assertThat(root.get("segments")).as("segments: " + body).isInstanceOf(Map.class);
		Map<String, Object> segments = (Map<String, Object>) root.get("segments");
		assertThat(segments).as("segments 키").containsKeys(SEGMENT_AXES.toArray(String[]::new));
		Map<String, List<Object>> axes = new LinkedHashMap<>();
		for (String axis : SEGMENT_AXES) {
			assertThat(segments.get(axis)).as("segments." + axis + ": " + body).isInstanceOf(List.class);
			axes.put(axis, (List<Object>) segments.get(axis));
		}
		return axes;
	}

	private static void collectKeys(Object node, List<String> keys) {
		if (node instanceof Map<?, ?> map) {
			map.forEach((key, value) -> {
				keys.add(String.valueOf(key));
				collectKeys(value, keys);
			});
		}
		else if (node instanceof List<?> list) {
			list.forEach((value) -> collectKeys(value, keys));
		}
	}

	/** 문장의 "30대 여성" 같은 소비자 연령대·성별. */
	public record ConsumerProfile(AgeGroup ageGroup, Gender gender) {
	}

	/**
	 * TC-DASH-010의 소표본 판정 대상. 셋 중 하나만 채운다: 상품 전체는 모두 {@code null}, 주 칸은 {@code week}(월요일), 고객군은
	 * {@code profile}과 {@code group}(예: 30대·여).
	 */
	public record SmallSampleTarget(String label, LocalDate week, ConsumerProfile profile, String group) {
	}

	/** 추이 표 한 줄. 전환율은 원문 문자열이고 빈 값이면 {@code null}이다. */
	private record TrendRow(String period, long uniqueViewers, long convertedViewers, String conversionRate,
			long purchases) {
	}

}
