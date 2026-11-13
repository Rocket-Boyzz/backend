package com.naeilmarket.rocket.dashboard.controller;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
import com.naeilmarket.rocket.dashboard.MetricsTestData;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;
import com.naeilmarket.rocket.support.MutableClock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * ROC-199 카테고리 비교 {@code proposed.categoryBaseline}과 판정 카드 {@code category}·{@code price}(공통 ADR-049 제안·ADR-029 제안,
 * ADR 2026-11-04-dashboard-category-baseline)를 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다. 기준값은 설정 기본값(소표본 30명, 가격 점검
 * 15%)이다. 이 동작의 TC 시나리오는 아직 {@code .feature}에 없다.
 *
 * <p>
 * 진열 2026-10-22(목) 10:00 KST, 오늘 2026-11-11(수) 12:00 KST. 이벤트는 모두 12:00 KST에 넣는다(구매는 13:00). 테스트마다 세부 카테고리를 새로
 * 만들어 다른 테스트의 상품이 섞이지 않게 한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProductCategoryBaselineApiTests {

	private static final LocalDate OCT_23 = LocalDate.of(2026, 10, 23);

	private static final LocalDate OCT_24 = LocalDate.of(2026, 10, 24);

	private static final LocalDate NOV_10 = LocalDate.of(2026, 11, 10);

	private static final Instant LISTED_AT = MetricsTestData.kst(LocalDate.of(2026, 10, 22), LocalTime.of(10, 0));

	private static final Instant NOW = MetricsTestData.kst(LocalDate.of(2026, 11, 11), LocalTime.NOON);

	/** ai 문서 4절 파이/케익 표본 13개의 판매 가격·전체 중량(g). 중앙값 1,863원. */
	private static final int[][] PIE_CAKE = { { 5590, 300 }, { 9720, 1053 }, { 4320, 171 }, { 5590, 408 },
			{ 3590, 192 }, { 4590, 468 }, { 5280, 240 }, { 3990, 324 }, { 5590, 408 }, { 4380, 232 }, { 5490, 336 },
			{ 3590, 192 }, { 5090, 215 } };

	/** {@link #rawNumberAfter}에 쓰는 응답 원문 앞부분(정규식). */
	private static final String BASELINE_RATE = "\"categoryBaseline\":\\{\"categoryName\":\"[^\"]*\",\"conversionRate\":";

	/** 평균 줄 구간({@code conversionInterval}). {@code null}이거나 {@code {lower, upper}}다. */
	private static final String INTERVAL = "(?:null|\\{\"lower\":[^,]*,\"upper\":[^}]*\\})";

	private static final String BASELINE_INTERVAL_UPPER = BASELINE_RATE
			+ "[^,]*,\"conversionInterval\":\\{\"lower\":[^,]*,\"upper\":";

	private static final String BASELINE_RATIO = BASELINE_RATE + "[^,]*,\"conversionInterval\":" + INTERVAL
			+ ",\"uniqueViewers\":[0-9]+,\"smallSample\":(?:true|false),\"ratio\":";

	private static final String TEST_PRODUCTS_RATE = "\"testProducts\":\\{\"conversionRate\":";

	private static final String TEST_PRODUCTS_INTERVAL_UPPER = TEST_PRODUCTS_RATE
			+ "[^,]*,\"conversionInterval\":\\{\"lower\":[^,]*,\"upper\":";

	private static final int CATEGORY_CARD = 1;

	private static final int PRICE_CARD = 4;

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
	@DisplayName("ROC-199: 기존 상품 평균과 다른 기업 테스트 상품 평균은 상품마다 센 고유 수의 합으로 만든다. 자사 상품·내린 상품·다른 카테고리·기간 밖 이벤트는 넣지 않는다")
	void averagesExistingAndOtherCompanyTestProducts() throws Exception {
		int categoryId = this.data.insertLeafCategory("g");
		Owned owned = ownedProduct(categoryId);
		// 보고 있는 상품: 40명 조회 10명 구매(0.25)
		viewAndBuy(owned.product(), 40, 10);
		// 기존 상품 E1: A 60명 조회 6명 구매, E2: A의 10명을 포함한 40명 조회 14명 구매. 상품마다 센 합이라 같은 소비자도 두 번 센다(합 100·20)
		TestProduct e1 = this.data.insertExistingTestProduct(categoryId);
		List<UUID> first = this.data.insertConsumers(60);
		view(e1, first, OCT_23);
		buy(e1, first.subList(0, 6), OCT_23);
		TestProduct e2 = this.data.insertExistingTestProduct(categoryId);
		List<UUID> second = new ArrayList<>(first.subList(0, 10));
		second.addAll(this.data.insertConsumers(30));
		view(e2, second, OCT_23);
		buy(e2, second.subList(0, 14), OCT_23);
		// 다른 기업 B·C의 테스트 상품: 조회 30·20명, 구매 6·4명(합 50·10)
		viewAndBuy(listedProductOfNewCompany(categoryId), 30, 6);
		viewAndBuy(listedProductOfNewCompany(categoryId), 20, 4);

		// 평균에 넣지 않는 것들(30명 조회 30명 구매씩)
		viewAndBuy(this.data.insertListedProduct(owned.companyId(), LISTED_AT, categoryId, 3000, null, null), 30, 30);
		TestProduct hiddenExisting = this.data.insertExistingTestProduct(categoryId);
		viewAndBuy(hiddenExisting, 30, 30);
		this.data.hide(hiddenExisting, MetricsTestData.kst(NOV_10, LocalTime.NOON));
		TestProduct hiddenTest = listedProductOfNewCompany(categoryId);
		viewAndBuy(hiddenTest, 30, 30);
		this.data.hide(hiddenTest, MetricsTestData.kst(NOV_10, LocalTime.NOON));
		viewAndBuy(this.data.insertExistingTestProduct(this.data.insertLeafCategory("g")), 30, 30);
		List<UUID> outside = this.data.insertConsumers(30);
		view(e1, outside, OCT_24);
		buy(e1, outside, OCT_24);

		String body = okBody(metrics(owned, "from", "2026-10-23", "to", "2026-10-23"));

		Map<String, Object> baseline = JsonPath.read(body, "$.proposed.categoryBaseline");
		assertThat(baseline).containsOnlyKeys("categoryName", "conversionRate", "conversionInterval", "uniqueViewers",
				"smallSample", "ratio", "judgement", "testProducts");
		assertThat(baseline).containsEntry("categoryName", this.data.categoryName(categoryId))
			.containsEntry("uniqueViewers", 100)
			.containsEntry("smallSample", false);
		assertThat(rawNumberAfter(body, BASELINE_RATE)).isEqualTo("0.2");
		// 이 상품 0.25 ÷ 기존 평균 0.2
		assertThat(rawNumberAfter(body, BASELINE_RATIO)).isEqualTo("1.25");
		// 이 상품 구간(10/40)이 평균 0.2를 포함한다
		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed.categoryBaseline.judgement"))
			.isEqualTo(Map.of("code", "similar", "tone", "neutral", "label", "비슷"));
		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed.categoryBaseline.testProducts"))
			.containsOnlyKeys("conversionRate", "conversionInterval", "uniqueViewers", "smallSample")
			.containsEntry("uniqueViewers", 50)
			.containsEntry("smallSample", false);
		assertThat(rawNumberAfter(body, TEST_PRODUCTS_RATE)).isEqualTo("0.2");
		// ROC-205: 평균 줄의 95% 구간은 합한 값(구매자 합 ÷ 조회자 합)의 윌슨 구간이다. 이 상품 구간과 같은 반올림(끝의 0 제거)
		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed.categoryBaseline.conversionInterval"))
			.isEqualTo(Map.of("lower", 0.133, "upper", 0.289));
		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed.categoryBaseline.testProducts.conversionInterval"))
			.isEqualTo(Map.of("lower", 0.112, "upper", 0.33));
		assertThat(rawNumberAfter(body, BASELINE_INTERVAL_UPPER)).isEqualTo("0.289");
		assertThat(rawNumberAfter(body, TEST_PRODUCTS_INTERVAL_UPPER)).isEqualTo("0.33");
		// 상품 개수·상품별 값·개인 단위 값은 없다
		assertThat(body).doesNotContain("productCount").doesNotContain("\"comparison\"");
	}

	@Test
	@DisplayName("ROC-199: 조회자가 있는 다른 기업의 테스트 상품이 2곳 미만이면 testProducts는 null이다(한 기업이 상품 둘을 가져도 한 곳). 기존 상품 평균은 그대로 나온다")
	void testProductsNullWithFewerThanTwoOtherCompanies() throws Exception {
		int categoryId = this.data.insertLeafCategory("g");
		Owned owned = ownedProduct(categoryId);
		viewAndBuy(owned.product(), 40, 10);
		viewAndBuy(this.data.insertExistingTestProduct(categoryId), 60, 6);
		// 기업 B: 상품 둘, 조회자 있음
		UUID companyB = this.data.insertCompany();
		viewAndBuy(this.data.insertListedProduct(companyB, LISTED_AT, categoryId, 3000, null, null), 20, 2);
		viewAndBuy(this.data.insertListedProduct(companyB, LISTED_AT, categoryId, 3000, null, null), 20, 2);
		// 기업 C: 조회자가 없고 구매만 있다(조회자가 없어 한 기업 값이 드러나는 것을 막으려고 기업 수에 세지 않는다)
		TestProduct purchaseOnly = listedProductOfNewCompany(categoryId);
		buy(purchaseOnly, this.data.insertConsumers(5), OCT_23);
		// 기업 D: 이벤트 없는 상품
		listedProductOfNewCompany(categoryId);

		String body = okBody(metrics(owned));

		assertThat((Object) JsonPath.read(body, "$.proposed.categoryBaseline.testProducts")).isNull();
		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed.categoryBaseline")).containsKey("testProducts");
		assertThat((Integer) JsonPath.read(body, "$.proposed.categoryBaseline.uniqueViewers")).isEqualTo(60);
		assertThat(rawNumberAfter(body, BASELINE_RATE)).isEqualTo("0.1");
		// ROC-205: testProducts가 null이어도 기존 평균 구간은 있다(6/60)
		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed.categoryBaseline.conversionInterval"))
			.isEqualTo(Map.of("lower", 0.047, "upper", 0.201));
	}

	@Test
	@DisplayName("ROC-199: 기존 평균의 고유 조회자 합이 30명 미만이면 값은 보이고 smallSample true·판정 보류다. 30명이면 판정한다. 이 상품이 30명 미만이어도 판정 보류다")
	void smallSampleBoundaries() throws Exception {
		// 기존 평균 29명 → 소표본, 판정 보류
		String below = okBody(metrics(baselineScenario(29, 3, 40, 20)));
		// 기존 평균 30명(0.1), 이 상품 20/40 → 하한이 평균보다 높아 "높음"
		String exact = okBody(metrics(baselineScenario(30, 3, 40, 20)));
		// 이 상품 29명 → 판정 보류. 30명(3/30, 상한 < 0.5)이면 판정한다
		String productBelow = okBody(metrics(baselineScenario(100, 50, 29, 3)));
		String productExact = okBody(metrics(baselineScenario(100, 50, 30, 3)));

		assertThat((Map<String, Object>) JsonPath.read(below, "$.proposed.categoryBaseline")).containsEntry("uniqueViewers",
				29).containsEntry("smallSample", true);
		assertThat(rawNumberAfter(below, BASELINE_RATE)).isEqualTo("0.103");
		assertThat(rawNumberAfter(below, BASELINE_RATIO)).isEqualTo("4.83");
		assertThat(judgement(below)).isEqualTo(Map.of("code", "insufficient", "tone", "neutral", "label", "판정 보류"));
		assertThat((Map<String, Object>) JsonPath.read(exact, "$.proposed.categoryBaseline")).containsEntry("uniqueViewers",
				30).containsEntry("smallSample", false);
		assertThat(judgement(exact)).isEqualTo(Map.of("code", "higher", "tone", "positive", "label", "높음"));
		assertThat(judgement(productBelow))
			.isEqualTo(Map.of("code", "insufficient", "tone", "neutral", "label", "판정 보류"));
		assertThat(rawNumberAfter(productBelow, BASELINE_RATIO)).isNotEqualTo("null");
		assertThat(judgement(productExact)).isEqualTo(Map.of("code", "lower", "tone", "caution", "label", "낮음"));
	}

	@Test
	@DisplayName("ROC-199: 카테고리 카드는 categoryBaseline.judgement와 같은 값이고, 낮음이면 basis에 응답 값(기존 평균 퍼센트)만 쓴다")
	void categoryCardMatchesBaselineJudgement() throws Exception {
		String body = okBody(metrics(baselineScenario(100, 50, 40, 4)));

		assertThat(judgement(body)).isEqualTo(Map.of("code", "lower", "tone", "caution", "label", "낮음"));
		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed.judgements[" + CATEGORY_CARD + "]"))
			.containsEntry("key", "category")
			.containsEntry("label", "카테고리 대비 반응")
			.containsEntry("judgement", judgement(body));
		assertThat((String) JsonPath.read(body, "$.proposed.judgements[" + CATEGORY_CARD + "].basis"))
			.contains("같은 카테고리 기존 상품 평균(50.0%)")
			.contains("상한")
			.endsWith("낮습니다.");
		assertThat(rawNumberAfter(body, BASELINE_RATIO)).isEqualTo("0.2");
		assertThat((List<String>) JsonPath.read(body, "$.proposed.judgements[*].key"))
			.containsExactly("sample", "category", "trend", "target", "price");
		assertThat((List<String>) JsonPath.read(body, "$.proposed.judgements[*].label"))
			.containsExactly("표본 충분도", "카테고리 대비 반응", "기간 추이", "핵심 타깃", "가격 검토 방향");
	}

	@Test
	@DisplayName("ROC-199: 반응이 낮고 카테고리 중앙값 대비 가격 차이가 15% 이상이면 '가격 먼저 점검', 15% 미만이면 '점검 신호 없음'이다(정확히 15%도 점검, 반올림 전 값으로 비교)")
	void priceCheckBoundary() throws Exception {
		int categoryId = pieCake();
		viewAndBuy(this.data.insertExistingTestProduct(categoryId), 100, 50);

		// 100g당 2,166.67원 → 중앙값 1,863원 대비 +16.3%
		String over = okBody(metrics(lowReactionProduct(categoryId, 5200, "240")));
		// 100g당 2,083.33원 → +11.8%
		String under = okBody(metrics(lowReactionProduct(categoryId, 5000, "240")));
		// 2,000g: 42,849원이면 정확히 +15%(1,863 × 2,000 × 1.15 = 4,284,900 = 42,849 × 100)
		String exact = okBody(metrics(lowReactionProduct(categoryId, 42849, "2000")));
		// 42,848원은 +14.9973%라 응답 diffRate는 0.15로 반올림되지만 반올림 전 값은 15% 미만이다
		String justUnder = okBody(metrics(lowReactionProduct(categoryId, 42848, "2000")));

		assertThat(priceJudgement(over)).isEqualTo(Map.of("code", "check_price", "tone", "caution", "label", "가격 먼저 점검"));
		assertThat(priceJudgement(under))
			.isEqualTo(Map.of("code", "no_signal", "tone", "neutral", "label", "점검 신호 없음"));
		assertThat(priceJudgement(exact)).isEqualTo(Map.of("code", "check_price", "tone", "caution", "label", "가격 먼저 점검"));
		assertThat(rawNumberAfter(justUnder, "\"pricePosition\":\\{\"diffRate\":")).isEqualTo("0.15");
		assertThat(priceJudgement(justUnder))
			.isEqualTo(Map.of("code", "no_signal", "tone", "neutral", "label", "점검 신호 없음"));
		assertThat((Map<String, Object>) JsonPath.read(over, "$.proposed.judgements[" + PRICE_CARD + "]"))
			.containsEntry("key", "price")
			.containsEntry("label", "가격 검토 방향");
		assertThat((String) JsonPath.read(over, "$.proposed.judgements[" + PRICE_CARD + "].basis")).contains("16.3%")
			.contains("15%");
	}

	@Test
	@DisplayName("ROC-199: 반응이 낮지 않으면 가격이 높아도 '점검 신호 없음', 카테고리 판정이 보류거나 가격 위치가 없으면 '판정 보류'다")
	void priceJudgementNeedsLowReaction() throws Exception {
		int categoryId = pieCake();
		viewAndBuy(this.data.insertExistingTestProduct(categoryId), 100, 50);
		// 반응이 높음(36/40, 구간 하한 > 기존 평균 0.5)인 비싼 상품
		Owned high = ownedProductWithWeight(categoryId, 5200, "240");
		viewAndBuy(high.product(), 40, 36);
		// 이 상품 조회자 10명 → 카테고리 판정 보류
		Owned small = ownedProductWithWeight(categoryId, 5200, "240");
		viewAndBuy(small.product(), 10, 1);
		// 반응은 낮은데 중량이 없어 가격 위치가 없다
		Owned noWeight = ownedProduct(categoryId);
		viewAndBuy(noWeight.product(), 40, 4);

		String highBody = okBody(metrics(high));
		String smallBody = okBody(metrics(small));
		String noWeightBody = okBody(metrics(noWeight));

		assertThat(judgement(highBody)).containsEntry("code", "higher");
		assertThat(priceJudgement(highBody))
			.isEqualTo(Map.of("code", "no_signal", "tone", "neutral", "label", "점검 신호 없음"));
		assertThat(judgement(smallBody)).containsEntry("code", "insufficient");
		assertThat(priceJudgement(smallBody))
			.isEqualTo(Map.of("code", "insufficient", "tone", "neutral", "label", "판정 보류"));
		assertThat(judgement(noWeightBody)).containsEntry("code", "lower");
		assertThat((Object) JsonPath.read(noWeightBody, "$.proposed.pricePosition")).isNull();
		assertThat(priceJudgement(noWeightBody))
			.isEqualTo(Map.of("code", "insufficient", "tone", "neutral", "label", "판정 보류"));
	}

	@Test
	@DisplayName("ROC-199: 세부 카테고리가 아니면 categoryBaseline은 null(키는 있다)이고 카테고리·가격 카드는 판정 보류다")
	void nullForNonLeafCategory() throws Exception {
		UUID companyId = this.data.insertCompany();
		Owned owned = new Owned(companyId, this.data.insertListedProduct(companyId, LISTED_AT));
		viewAndBuy(owned.product(), 40, 10);

		String body = okBody(metrics(owned));

		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed")).containsKey("categoryBaseline");
		assertThat((Object) JsonPath.read(body, "$.proposed.categoryBaseline")).isNull();
		assertThat((List<String>) JsonPath.read(body, "$.proposed.judgements[*].key"))
			.containsExactly("sample", "category", "trend", "target", "price");
		assertThat((String) JsonPath.read(body, "$.proposed.judgements[1].judgement.code")).isEqualTo("insufficient");
		assertThat((String) JsonPath.read(body, "$.proposed.judgements[4].judgement.code")).isEqualTo("insufficient");
	}

	@Test
	@DisplayName("ROC-199: 비교할 기존 상품이 없으면 categoryBaseline은 값 없음(conversionRate·ratio null, 조회자 0명, 소표본, 판정 보류)이고 testProducts는 null이다")
	void noComparisonProducts() throws Exception {
		int categoryId = this.data.insertLeafCategory("g");
		Owned owned = ownedProduct(categoryId);
		viewAndBuy(owned.product(), 40, 10);

		String body = okBody(metrics(owned));

		Map<String, Object> baseline = JsonPath.read(body, "$.proposed.categoryBaseline");
		assertThat(baseline).containsEntry("categoryName", this.data.categoryName(categoryId))
			.containsEntry("conversionRate", null)
			.containsEntry("conversionInterval", null)
			.containsEntry("uniqueViewers", 0)
			.containsEntry("smallSample", true)
			.containsEntry("ratio", null)
			.containsEntry("testProducts", null);
		assertThat(judgement(body)).isEqualTo(Map.of("code", "insufficient", "tone", "neutral", "label", "판정 보류"));
	}

	@Test
	@DisplayName("ROC-199: 운영 기간과 겹치지 않는 기간이면 categoryBaseline은 null이고, 데이터 없음(이 상품 조회·구매 0건)이면 기존 평균은 나오되 ratio는 null·판정 보류다")
	void noOverlapAndNoData() throws Exception {
		int categoryId = this.data.insertLeafCategory("g");
		viewAndBuy(this.data.insertExistingTestProduct(categoryId), 100, 50);
		Owned noData = ownedProduct(categoryId);

		String noOverlap = okBody(metrics(noData, "from", "2026-10-01", "to", "2026-10-20"));
		String empty = okBody(metrics(noData));

		assertThat((Object) JsonPath.read(noOverlap, "$.proposed.categoryBaseline")).isNull();
		assertThat((Map<String, Object>) JsonPath.read(noOverlap, "$.proposed")).containsKey("categoryBaseline");
		assertThat((Integer) JsonPath.read(empty, "$.core.uniqueViewers")).isZero();
		assertThat(rawNumberAfter(empty, BASELINE_RATE)).isEqualTo("0.5");
		assertThat((Object) JsonPath.read(empty, "$.proposed.categoryBaseline.ratio")).isNull();
		assertThat(judgement(empty)).isEqualTo(Map.of("code", "insufficient", "tone", "neutral", "label", "판정 보류"));
	}

	// ===== 도우미 =====

	/**
	 * 새 세부 카테고리에 기존 상품 하나(조회자 baseViewers명·구매자 baseBuyers명)와 보고 있는 상품(조회자 viewers명·구매자 buyers명)을 만든다.
	 */
	private Owned baselineScenario(int baseViewers, int baseBuyers, int viewers, int buyers) {
		int categoryId = this.data.insertLeafCategory("g");
		viewAndBuy(this.data.insertExistingTestProduct(categoryId), baseViewers, baseBuyers);
		Owned owned = ownedProduct(categoryId);
		viewAndBuy(owned.product(), viewers, buyers);
		return owned;
	}

	/** 조회자 40명 중 4명이 구매하는(전환율 0.1) 중량 있는 상품. 기존 평균 0.5와 비교하면 낮음이다. */
	private Owned lowReactionProduct(int categoryId, int price, String totalAmount) {
		Owned owned = ownedProductWithWeight(categoryId, price, totalAmount);
		viewAndBuy(owned.product(), 40, 4);
		return owned;
	}

	/** 파이/케익 표본 13개가 있는 세부 카테고리(중앙값 1,863원). */
	private int pieCake() {
		int categoryId = this.data.insertLeafCategory("g");
		for (int[] sample : PIE_CAKE) {
			this.data.insertExistingProduct(categoryId, sample[0], BigDecimal.valueOf(sample[1]), "g");
		}
		return categoryId;
	}

	private Owned ownedProduct(int categoryId) {
		UUID companyId = this.data.insertCompany();
		return new Owned(companyId, this.data.insertListedProduct(companyId, LISTED_AT, categoryId, 3000, null, null));
	}

	private Owned ownedProductWithWeight(int categoryId, int price, String totalAmount) {
		UUID companyId = this.data.insertCompany();
		return new Owned(companyId, this.data.insertListedProduct(companyId, LISTED_AT, categoryId, price,
				new BigDecimal(totalAmount), "g"));
	}

	/** 새 기업이 진열 중인 테스트 상품. */
	private TestProduct listedProductOfNewCompany(int categoryId) {
		return this.data.insertListedProduct(this.data.insertCompany(), LISTED_AT, categoryId, 3000, null, null);
	}

	/** 새 소비자 viewers명이 10-23 12:00에 조회하고, 그중 buyers명이 13:00에 구매한다. */
	private void viewAndBuy(TestProduct product, int viewers, int buyers) {
		List<UUID> consumers = this.data.insertConsumers(viewers);
		view(product, consumers, OCT_23);
		buy(product, consumers.subList(0, buyers), OCT_23);
	}

	private void view(TestProduct product, List<UUID> consumers, LocalDate date) {
		this.data.events(product, consumers, "product_view", MetricsTestData.kst(date, LocalTime.NOON));
	}

	private void buy(TestProduct product, List<UUID> consumers, LocalDate date) {
		if (!consumers.isEmpty()) {
			this.data.purchases(product, consumers, MetricsTestData.kst(date, LocalTime.of(13, 0)));
		}
	}

	private static Map<String, Object> judgement(String body) {
		return JsonPath.read(body, "$.proposed.categoryBaseline.judgement");
	}

	private static Map<String, Object> priceJudgement(String body) {
		return JsonPath.read(body, "$.proposed.judgements[" + PRICE_CARD + "].judgement");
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
	 * 응답 원문에서 {@code prefixRegex}(정규식) 바로 뒤에 오는 숫자의 원문. 숫자로 읽지 않고 원문을 보므로 0.2를 기대할 때 0.20이 통과하지
	 * 않는다({@code ProductJudgementsApiTests}와 같은 방식). 앞부분은 응답에서 한 번만 나와야 한다.
	 */
	private static String rawNumberAfter(String body, String prefixRegex) {
		Matcher matcher = Pattern.compile(prefixRegex + "([^,}\\]]*)[,}\\]]").matcher(body);
		assertThat(matcher.find()).as(prefixRegex + " / " + body).isTrue();
		String value = matcher.group(1);
		assertThat(matcher.find()).as("한 번만 나와야 한다: " + prefixRegex).isFalse();
		return value;
	}

	private static String okBody(MvcResult result) throws Exception {
		String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
		assertThat(result.getResponse().getStatus()).as(body).isEqualTo(200);
		return body;
	}

	private record Owned(UUID companyId, TestProduct product) {
	}

}
