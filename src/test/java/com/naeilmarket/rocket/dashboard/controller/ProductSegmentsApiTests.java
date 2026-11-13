package com.naeilmarket.rocket.dashboard.controller;

import java.nio.charset.StandardCharsets;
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

import static com.naeilmarket.rocket.consumer.entity.AgeGroup.FIFTIES_AND_OVER;
import static com.naeilmarket.rocket.consumer.entity.AgeGroup.FORTIES;
import static com.naeilmarket.rocket.consumer.entity.AgeGroup.TEENS;
import static com.naeilmarket.rocket.consumer.entity.AgeGroup.THIRTIES;
import static com.naeilmarket.rocket.consumer.entity.AgeGroup.TWENTIES;
import static com.naeilmarket.rocket.consumer.entity.Gender.FEMALE;
import static com.naeilmarket.rocket.consumer.entity.Gender.MALE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * ROC-136 연령대·성별·연령대×성별 고객군 {@code segments}(지표 정의 초안 ROC-157 1·2·4·5.3·7절, ADR 2026-11-02-dashboard-segments)를
 * PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 *
 * <p>
 * 진열 시각은 2026-10-26(월) 10:00 KST, 오늘은 2026-11-08(일) 12:00 KST로 시계를 멈춘다. 운영 기간은 2026-10-26 ~ 2026-11-08이다. 고객군은
 * 이벤트 행의 {@code ageGroup}·{@code gender}(기록 시점 값)로 나누고, 산식은 core와 같다(기간 안 고유 조회자·고유 구매자, 전환율 =
 * 고유 구매자 ÷ 고유 조회자).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProductSegmentsApiTests {

	private static final LocalDate OCT_27 = LocalDate.of(2026, 10, 27);

	private static final LocalDate OCT_28 = LocalDate.of(2026, 10, 28);

	private static final Instant LISTED_AT = MetricsTestData.kst(LocalDate.of(2026, 10, 26), LocalTime.of(10, 0));

	private static final Instant NOW = MetricsTestData.kst(LocalDate.of(2026, 11, 8), LocalTime.NOON);

	private static final List<String> AXES = List.of("ageGroup", "gender", "ageGroupGender");

	private static final List<String> CELL_KEYS = List.of("group", "uniqueViewers", "uniqueBuyers", "rate", "smallSample");

	private static final List<String> AGE_GROUPS = List.of("10대", "20대", "30대", "40대", "50대+");

	private static final List<String> GENDERS = List.of("여", "남");

	/** 연령대 우선. 가운데 점은 U+00B7이다. */
	private static final List<String> AGE_GROUP_GENDERS = List.of("10대·여", "10대·남", "20대·여",
			"20대·남", "30대·여", "30대·남", "40대·여", "40대·남", "50대+·여", "50대+·남");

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

	// ===== 응답 모양·칸·순서(초안 4·7절) =====

	@Test
	@DisplayName("ROC-136: segments는 ageGroup·gender·ageGroupGender 세 배열을 가진 객체이고, 칸 키는 group·uniqueViewers·uniqueBuyers·rate·smallSample(ROC-137)뿐이다(개인 값 없음)")
	void segmentsShape() throws Exception {
		Owned owned = ownedProduct();
		List<UUID> consumers = insertHandCalculatedExample(owned.product());

		String body = okBody(metrics(owned));

		assertThat((Map<String, Object>) JsonPath.read(body, "$")).containsOnlyKeys("productId", "range", "collection",
				"core", "conversionRate", "trend", "segments", "proposed");
		assertThat((Map<String, Object>) JsonPath.read(body, "$.segments")).containsOnlyKeys(AXES);
		for (String axis : AXES) {
			for (Map<String, Object> cell : (List<Map<String, Object>>) JsonPath.read(body, "$.segments." + axis)) {
				assertThat(cell.keySet()).as(axis + ": " + cell).containsExactlyInAnyOrderElementsOf(CELL_KEYS);
			}
		}
		assertThat(body).doesNotContain("consumerId").doesNotContain("nickname")
			.doesNotContain("지표소비자-");
		for (UUID consumer : consumers) {
			assertThat(body).doesNotContain(consumer.toString());
		}
	}

	@Test
	@DisplayName("ROC-136: 칸은 연령대 5(10대·20대·30대·40대·50대+)·성별 2(여·남)·교차 10(연령대 우선, {연령대}·{성별}, U+00B7)개이고 조회자 0인 칸도 빠지지 않는다")
	void cellsAndOrder() throws Exception {
		Owned owned = ownedProduct();
		// 30대 남 한 명만 조회한다. 나머지 칸은 모두 0명이다.
		this.data.view(owned.product(), this.data.insertConsumer(THIRTIES, MALE), kst(OCT_27, 12));

		String body = okBody(metrics(owned));

		assertThat(groups(body, "ageGroup")).containsExactlyElementsOf(AGE_GROUPS);
		assertThat(groups(body, "gender")).containsExactlyElementsOf(GENDERS);
		assertThat(groups(body, "ageGroupGender")).containsExactlyElementsOf(AGE_GROUP_GENDERS);
		for (String group : groups(body, "ageGroupGender")) {
			assertThat(group).matches("^(10대|20대|30대|40대|50대\\+)·(여|남)$");
		}
		assertThat(cells(body, "ageGroupGender")).containsExactly(cell("10대·여", 0, 0, null),
				cell("10대·남", 0, 0, null), cell("20대·여", 0, 0, null), cell("20대·남", 0, 0, null),
				cell("30대·여", 0, 0, null), cell("30대·남", 1, 0, "0"), cell("40대·여", 0, 0, null),
				cell("40대·남", 0, 0, null), cell("50대+·여", 0, 0, null), cell("50대+·남", 0, 0, null));
		assertThat((Map<String, Object>) JsonPath.read(body, "$.segments.ageGroupGender[0]")).containsKey("rate");
	}

	// ===== 산식(초안 2·4절) =====

	@Test
	@DisplayName("ROC-136: 고객군별 고유 조회자·고유 구매자·rate는 손 계산과 같다. 반복 조회·반복 구매는 1명으로 센다")
	void handCalculatedValues() throws Exception {
		Owned owned = ownedProduct();
		insertHandCalculatedExample(owned.product());

		String body = okBody(metrics(owned));

		assertThat(cells(body, "ageGroup")).containsExactly(cell("10대", 1, 0, "0"), cell("20대", 1, 0, "0"),
				cell("30대", 3, 2, "0.667"), cell("40대", 3, 1, "0.333"), cell("50대+", 1, 1, "1"));
		assertThat(cells(body, "gender")).containsExactly(cell("여", 4, 2, "0.5"), cell("남", 5, 2, "0.4"));
		assertThat(cells(body, "ageGroupGender")).containsExactly(cell("10대·여", 1, 0, "0"),
				cell("10대·남", 0, 0, null), cell("20대·여", 0, 0, null), cell("20대·남", 1, 0, "0"),
				cell("30대·여", 2, 1, "0.5"), cell("30대·남", 1, 1, "1"), cell("40대·여", 0, 0, null),
				cell("40대·남", 3, 1, "0.333"), cell("50대+·여", 1, 1, "1"), cell("50대+·남", 0, 0, null));
	}

	@Test
	@DisplayName("ROC-136: 프로필이 바뀌지 않으면 각 축의 uniqueViewers·uniqueBuyers 합은 core.uniqueViewers·uniqueBuyers와 같다")
	void axisSumsEqualCore() throws Exception {
		Owned owned = ownedProduct();
		insertHandCalculatedExample(owned.product());

		String body = okBody(metrics(owned));

		int coreViewers = JsonPath.read(body, "$.core.uniqueViewers");
		int coreBuyers = JsonPath.read(body, "$.core.uniqueBuyers");
		assertThat(coreViewers).isEqualTo(9);
		assertThat(coreBuyers).isEqualTo(4);
		for (String axis : AXES) {
			assertThat(sum(body, axis, "uniqueViewers")).as(axis).isEqualTo(coreViewers);
			assertThat(sum(body, axis, "uniqueBuyers")).as(axis).isEqualTo(coreBuyers);
		}
	}

	@Test
	@DisplayName("ROC-136: 고객군 rate는 소수 셋째 자리 HALF_UP이다. 50대+ 남 16명 중 1명 구매 → 0.0625 → 0.063(짝수 반올림이면 0.062)")
	void rateIsRoundedHalfUp() throws Exception {
		Owned owned = ownedProduct();
		List<UUID> viewers = this.data.insertConsumers(16, FIFTIES_AND_OVER, MALE);
		this.data.events(owned.product(), viewers, "product_view", kst(OCT_27, 12));
		this.data.purchase(owned.product(), viewers.get(0), kst(OCT_27, 13));

		String body = okBody(metrics(owned));

		assertThat(cells(body, "ageGroup").get(4)).isEqualTo(cell("50대+", 16, 1, "0.063"));
		assertThat(cells(body, "gender").get(1)).isEqualTo(cell("남", 16, 1, "0.063"));
		assertThat(cells(body, "ageGroupGender").get(9)).isEqualTo(cell("50대+·남", 16, 1, "0.063"));
	}

	@Test
	@DisplayName("ROC-136: 기간 전에 보고 기간 안에 산 고객군은 uniqueViewers 0·uniqueBuyers 1·rate null이다(구매만 있는 칸)")
	void purchaseOnlyCell() throws Exception {
		Owned owned = ownedProduct();
		UUID buyer = this.data.insertConsumer(FORTIES, FEMALE);
		this.data.view(owned.product(), buyer, kst(OCT_27, 12));
		this.data.purchase(owned.product(), buyer, kst(OCT_28, 12));
		this.data.view(owned.product(), this.data.insertConsumer(TWENTIES, MALE), kst(OCT_28, 12));

		String body = okBody(metrics(owned, "from", "2026-10-28", "to", "2026-10-28"));

		assertThat(cells(body, "ageGroup")).containsExactly(cell("10대", 0, 0, null), cell("20대", 1, 0, "0"),
				cell("30대", 0, 0, null), cell("40대", 0, 1, null), cell("50대+", 0, 0, null));
		assertThat(cells(body, "gender")).containsExactly(cell("여", 0, 1, null), cell("남", 1, 0, "0"));
		assertThat(cells(body, "ageGroupGender").get(6)).isEqualTo(cell("40대·여", 0, 1, null));
	}

	@Test
	@DisplayName("ROC-136: 기간 안에 조회 없이 구매만 있어도 데이터 있음이라 5·2·10칸이 나오고, 그 칸은 uniqueViewers 0·uniqueBuyers 1·rate null이다")
	void purchaseOnlyRangeIsNotNoData() throws Exception {
		Owned owned = ownedProduct();
		UUID buyer = this.data.insertConsumer(THIRTIES, MALE);
		this.data.view(owned.product(), buyer, kst(OCT_27, 12));
		this.data.purchase(owned.product(), buyer, kst(OCT_28, 12));

		String body = okBody(metrics(owned, "from", "2026-10-28", "to", "2026-10-28"));

		assertThat((Integer) JsonPath.read(body, "$.core.views")).isZero();
		assertThat(groups(body, "ageGroup")).containsExactlyElementsOf(AGE_GROUPS);
		assertThat(groups(body, "gender")).containsExactlyElementsOf(GENDERS);
		assertThat(groups(body, "ageGroupGender")).containsExactlyElementsOf(AGE_GROUP_GENDERS);
		assertThat(cells(body, "ageGroup").get(2)).isEqualTo(cell("30대", 0, 1, null));
		assertThat(cells(body, "gender").get(1)).isEqualTo(cell("남", 0, 1, null));
		assertThat(cells(body, "ageGroupGender").get(5)).isEqualTo(cell("30대·남", 0, 1, null));
	}

	@Test
	@DisplayName("ROC-136: 탈퇴한 소비자의 이벤트도 고객군에 센다(이벤트 보존, consumer 조인 없음)")
	void countsWithdrawnConsumers() throws Exception {
		Owned owned = ownedProduct();
		UUID withdrawn = this.data.insertWithdrawnConsumer();
		this.data.view(owned.product(), withdrawn, kst(OCT_27, 12));
		this.data.purchase(owned.product(), withdrawn, kst(OCT_27, 13));

		String body = okBody(metrics(owned));

		// insertWithdrawnConsumer는 기본 프로필 20대·여다(MetricsTestData)
		assertThat(cells(body, "ageGroup").get(1)).isEqualTo(cell("20대", 1, 1, "1"));
		assertThat(cells(body, "gender").get(0)).isEqualTo(cell("여", 1, 1, "1"));
		assertThat(cells(body, "ageGroupGender").get(2)).isEqualTo(cell("20대·여", 1, 1, "1"));
	}

	@Test
	@DisplayName("ROC-136: impression·cart_add, 다른 상품(같은 기업·다른 기업)의 조회·구매, 기간 밖 이벤트는 고객군에 쓰지 않는다")
	void ignoresOtherEventsProductsAndPeriods() throws Exception {
		Owned owned = ownedProduct();
		TestProduct sibling = this.data.insertListedProduct(owned.companyId(), LISTED_AT);
		TestProduct otherCompany = this.data.insertListedProduct(this.data.insertCompany(), LISTED_AT);
		UUID counted = this.data.insertConsumer(TWENTIES, MALE);
		this.data.view(owned.product(), counted, kst(OCT_28, 12));
		UUID teen = this.data.insertConsumer(TEENS, FEMALE);
		this.data.event(owned.product(), teen, "impression", kst(OCT_28, 12));
		this.data.event(owned.product(), teen, "cart_add", kst(OCT_28, 12));
		this.data.view(sibling, teen, kst(OCT_28, 12));
		this.data.purchase(sibling, teen, kst(OCT_28, 13));
		this.data.view(otherCompany, teen, kst(OCT_28, 12));
		this.data.purchase(otherCompany, teen, kst(OCT_28, 13));
		UUID outside = this.data.insertConsumer(FIFTIES_AND_OVER, MALE);
		this.data.view(owned.product(), outside, kst(OCT_27, 23));
		this.data.purchase(owned.product(), outside, Instant.parse("2026-10-28T15:00:00Z"));

		String body = okBody(metrics(owned, "from", "2026-10-28", "to", "2026-10-28"));

		assertThat(cells(body, "ageGroup")).containsExactly(cell("10대", 0, 0, null), cell("20대", 1, 0, "0"),
				cell("30대", 0, 0, null), cell("40대", 0, 0, null), cell("50대+", 0, 0, null));
		assertThat(cells(body, "gender")).containsExactly(cell("여", 0, 0, null), cell("남", 1, 0, "0"));
		assertThat(sum(body, "ageGroupGender", "uniqueViewers")).isEqualTo(1);
		assertThat(sum(body, "ageGroupGender", "uniqueBuyers")).isZero();
	}

	@Test
	@DisplayName("ROC-136: 같은 소비자의 프로필이 기간 중 바뀌면 이벤트 행의 값을 따라 두 고객군에 모두 센다(30대 → 40대, 성별은 한 번)")
	void changedProfileCountsInBothGroups() throws Exception {
		Owned owned = ownedProduct();
		UUID consumer = this.data.insertConsumer(THIRTIES, FEMALE);
		this.data.view(owned.product(), consumer, kst(OCT_27, 12));
		this.data.changeProfile(consumer, FORTIES, FEMALE);
		this.data.view(owned.product(), consumer, kst(OCT_28, 12));
		this.data.purchase(owned.product(), consumer, kst(OCT_28, 13));

		String body = okBody(metrics(owned));

		assertThat(cells(body, "ageGroup")).containsExactly(cell("10대", 0, 0, null), cell("20대", 0, 0, null),
				cell("30대", 1, 0, "0"), cell("40대", 1, 1, "1"), cell("50대+", 0, 0, null));
		assertThat(cells(body, "gender")).containsExactly(cell("여", 1, 1, "1"), cell("남", 0, 0, null));
		assertThat(cells(body, "ageGroupGender").get(4)).isEqualTo(cell("30대·여", 1, 0, "0"));
		assertThat(cells(body, "ageGroupGender").get(6)).isEqualTo(cell("40대·여", 1, 1, "1"));
		assertThat((Integer) JsonPath.read(body, "$.core.uniqueViewers")).isEqualTo(1);
	}

	// ===== 데이터 없음(초안 5.3절) =====

	@Test
	@DisplayName("ROC-136: 데이터 없음(조회·구매 0건, impression·cart_add만, 요청 기간 안 0건)이면 segments는 세 배열이 빈 객체다")
	void noDataMeansEmptyArrays() throws Exception {
		Owned none = ownedProduct();
		Owned onlyOtherEvents = ownedProduct();
		UUID consumer = this.data.insertConsumer(THIRTIES, MALE);
		this.data.event(onlyOtherEvents.product(), consumer, "impression", kst(OCT_27, 12));
		this.data.event(onlyOtherEvents.product(), consumer, "cart_add", kst(OCT_27, 12));
		Owned outsideRange = ownedProduct();
		this.data.view(outsideRange.product(), consumer, kst(OCT_27, 12));
		this.data.purchase(outsideRange.product(), consumer, kst(OCT_27, 13));

		assertEmptySegments(okBody(metrics(none)));
		assertEmptySegments(okBody(metrics(onlyOtherEvents)));
		assertEmptySegments(okBody(metrics(outsideRange, "from", "2026-11-02", "to", "2026-11-08")));
	}

	@Test
	@DisplayName("ROC-136: 운영 기간과 겹치지 않는 요청(진열 전·오늘 뒤)이면 segments는 세 배열이 빈 객체다")
	void noOverlapMeansEmptyArrays() throws Exception {
		Owned owned = ownedProduct();
		this.data.view(owned.product(), this.data.insertConsumer(THIRTIES, MALE), kst(OCT_27, 12));

		assertEmptySegments(okBody(metrics(owned, "from", "2026-10-01", "to", "2026-10-20")));
		assertEmptySegments(okBody(metrics(owned, "from", "2026-11-09", "to", "2026-11-30")));
	}

	// ===== 도우미 =====

	/**
	 * 손 계산 예. 시각은 모두 10-27 KST다.
	 *
	 * <pre>
	 * 소비자 고객군       조회  구매
	 * A      30대·여      2     2
	 * B      30대·여      1     0
	 * C      30대·남      1     1
	 * D      20대·남      3     0
	 * E      50대+·여     1     3
	 * F      10대·여      1     0
	 * G      40대·남      1     0
	 * H      40대·남      1     1
	 * I      40대·남      1     0
	 * </pre>
	 * 연령대 10대 1·0·0, 20대 1·0·0, 30대 3·2·0.667, 40대 3·1·0.333, 50대+ 1·1·1. 성별 여 4·2·0.5, 남 5·2·0.4. core 고유 조회자 9, 고유
	 * 구매자 4.
	 * @return 만든 소비자 ID(응답에 없는지 볼 때 쓴다)
	 */
	private List<UUID> insertHandCalculatedExample(TestProduct product) {
		List<UUID> consumers = new ArrayList<>();
		consumers.add(consumer(product, THIRTIES, FEMALE, 2, 2));
		consumers.add(consumer(product, THIRTIES, FEMALE, 1, 0));
		consumers.add(consumer(product, THIRTIES, MALE, 1, 1));
		consumers.add(consumer(product, TWENTIES, MALE, 3, 0));
		consumers.add(consumer(product, FIFTIES_AND_OVER, FEMALE, 1, 3));
		consumers.add(consumer(product, TEENS, FEMALE, 1, 0));
		consumers.add(consumer(product, FORTIES, MALE, 1, 0));
		consumers.add(consumer(product, FORTIES, MALE, 1, 1));
		consumers.add(consumer(product, FORTIES, MALE, 1, 0));
		return consumers;
	}

	/** 그 프로필의 소비자를 만들어 10-27 09시부터 조회를, 15시부터 구매를 그 횟수만큼 넣는다. */
	private UUID consumer(TestProduct product, AgeGroup ageGroup, Gender gender, int views, int purchases) {
		UUID consumerId = this.data.insertConsumer(ageGroup, gender);
		for (int i = 0; i < views; i++) {
			this.data.view(product, consumerId, kst(OCT_27, 9 + i));
		}
		for (int i = 0; i < purchases; i++) {
			this.data.purchase(product, consumerId, kst(OCT_27, 15 + i));
		}
		return consumerId;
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

	/**
	 * 기대하는 칸. rate는 응답 숫자를 문자열로 바꾼 값(0.667, 0.5, 1, 0)과 비교한다. 0.50·1.0처럼 다른 모양이면 실패한다. smallSample은 기본
	 * 기준(30명) 미만이면 true다(ROC-137).
	 */
	private static Map<String, Object> cell(String group, int uniqueViewers, int uniqueBuyers, String rate) {
		Map<String, Object> cell = new LinkedHashMap<>();
		cell.put("group", group);
		cell.put("uniqueViewers", uniqueViewers);
		cell.put("uniqueBuyers", uniqueBuyers);
		cell.put("rate", rate);
		cell.put("smallSample", uniqueViewers < 30);
		return cell;
	}

	/** 응답 segments의 한 축을 {@link #cell} 모양으로 바꾼다(rate는 문자열, null은 그대로). */
	private static List<Map<String, Object>> cells(String body, String axis) {
		List<Map<String, Object>> items = JsonPath.read(body, "$.segments." + axis);
		List<Map<String, Object>> cells = new ArrayList<>();
		for (Map<String, Object> item : items) {
			Map<String, Object> cell = new LinkedHashMap<>(item);
			Object rate = item.get("rate");
			cell.put("rate", (rate != null) ? String.valueOf(rate) : null);
			cells.add(cell);
		}
		return cells;
	}

	private static List<String> groups(String body, String axis) {
		return JsonPath.read(body, "$.segments." + axis + "[*].group");
	}

	private static int sum(String body, String axis, String key) {
		return cells(body, axis).stream().mapToInt((cell) -> (Integer) cell.get(key)).sum();
	}

	private static void assertEmptySegments(String body) {
		assertThat((Map<String, Object>) JsonPath.read(body, "$")).containsKey("segments");
		Map<String, Object> segments = JsonPath.read(body, "$.segments");
		assertThat(segments).as(body).containsOnlyKeys(AXES);
		for (String axis : AXES) {
			assertThat((List<Object>) segments.get(axis)).as(axis + ": " + body).isEmpty();
		}
	}

	private static String okBody(MvcResult result) throws Exception {
		String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
		assertThat(result.getResponse().getStatus()).as(body).isEqualTo(200);
		return body;
	}

	private record Owned(UUID companyId, TestProduct product) {
	}

}
