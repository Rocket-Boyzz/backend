package com.naeilmarket.rocket.dashboard.controller;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Arrays;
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
 * ROC-138 가격 위치 {@code proposed.pricePosition}(ROC-159 댓글 2026-11-02, ai {@code docs/data/category-price-stat.md} 4절, ADR
 * 2026-11-03-dashboard-judgements)을 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다. 카테고리 통계는 ROC-123의 저장하지 않는 계산
 * ({@code CategoryPriceStatQuery.compute})으로 읽는다. 이 동작의 TC 시나리오는 아직 {@code .feature}에 없다.
 *
 * <p>
 * 진열 2026-10-26 10:00 KST, 오늘 2026-11-08 12:00 KST. 표본은 ai 문서 4절 파이/케익 13개(중앙값 1,863 · 25% 1,370 · 75% 1,888)다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProductPricePositionApiTests {

	private static final Instant LISTED_AT = MetricsTestData.kst(LocalDate.of(2026, 10, 26), LocalTime.of(10, 0));

	private static final Instant NOW = MetricsTestData.kst(LocalDate.of(2026, 11, 8), LocalTime.NOON);

	/** ai 문서 4절 파이/케익 표본 13개의 판매 가격·전체 중량(g). */
	private static final int[][] PIE_CAKE = { { 5590, 300 }, { 9720, 1053 }, { 4320, 171 }, { 5590, 408 },
			{ 3590, 192 }, { 4590, 468 }, { 5280, 240 }, { 3990, 324 }, { 5590, 408 }, { 4380, 232 }, { 5490, 336 },
			{ 3590, 192 }, { 5090, 215 } };

	/** {@link #rawNumberAfter}에 쓰는 응답 원문 앞부분(정규식). */
	private static final String DIFF_RATE = "\"pricePosition\":\\{\"diffRate\":";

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
	@DisplayName("ROC-138: 5,000원·240g 테스트 상품은 파이/케익 중앙값 1,863원 대비 +11.8%(diffRate 0.118)이고, 조회·구매가 없어도 pricePosition이 나온다")
	void pricePositionMatchesDocumentExample() throws Exception {
		int categoryId = pieCake("g");
		Owned owned = ownedProduct(categoryId, 5000, "240", "g");

		String body = okBody(metrics(owned));

		// 데이터 없음(조회·구매 0건)이어도 가격 위치는 기간과 관계없이 낸다
		assertThat((Integer) JsonPath.read(body, "$.core.views")).isZero();
		Map<String, Object> position = JsonPath.read(body, "$.proposed.pricePosition");
		// frontend dashboardTypes.ts pricePosition의 네 필드(diffRate·medianPrice·p25Price·p75Price)에 unitPrice·amountUnit을 더했다
		assertThat(position).containsOnlyKeys("diffRate", "medianPrice", "p25Price", "p75Price", "unitPrice",
				"amountUnit");
		assertThat(position).containsEntry("medianPrice", 1863)
			.containsEntry("p25Price", 1370)
			.containsEntry("p75Price", 1888)
			.containsEntry("unitPrice", 2083)
			.containsEntry("amountUnit", "g");
		assertThat(rawNumberAfter(body, DIFF_RATE)).isEqualTo("0.118");
		// 대시보드 조회는 통계 행을 저장하지 않는다(ROC-123 get()을 부르지 않음)
		assertThat(this.jdbc.queryForObject("select count(*) from \"categoryPriceStat\" where \"categoryId\" = ?",
				Long.class, categoryId))
			.isZero();
	}

	@Test
	@DisplayName("ROC-138: 중앙값보다 싸면 diffRate는 음수이고, 조회·구매가 있어도 가격 위치는 같다")
	void cheaperProductHasNegativeDiffRate() throws Exception {
		int categoryId = pieCake("g");
		Owned owned = ownedProduct(categoryId, 1500, "100", "g");
		UUID consumer = this.data.insertConsumer();
		this.data.view(owned.product(), consumer, MetricsTestData.kst(LocalDate.of(2026, 10, 27), LocalTime.NOON));

		String body = okBody(metrics(owned, "unit", "week"));

		assertThat(rawNumberAfter(body, DIFF_RATE)).isEqualTo("-0.195");
		assertThat((Integer) JsonPath.read(body, "$.proposed.pricePosition.unitPrice")).isEqualTo(1500);
	}

	@Test
	@DisplayName("ROC-138: ml 카테고리의 ml 테스트 상품은 amountUnit ml이다")
	void milliliterCategory() throws Exception {
		Owned owned = ownedProduct(pieCake("ml"), 5000, "240", "ml");

		String body = okBody(metrics(owned));

		assertThat((String) JsonPath.read(body, "$.proposed.pricePosition.amountUnit")).isEqualTo("ml");
		assertThat(rawNumberAfter(body, DIFF_RATE)).isEqualTo("0.118");
	}

	@Test
	@DisplayName("ROC-138: 카테고리 표본이 4개(insufficient)면 pricePosition은 null이다(키는 있다)")
	void insufficientStatsMeansNull() throws Exception {
		int categoryId = this.data.insertLeafCategory("g");
		for (int[] sample : Arrays.copyOf(PIE_CAKE, 4)) {
			this.data.insertExistingProduct(categoryId, sample[0], BigDecimal.valueOf(sample[1]), "g");
		}

		assertNullPosition(okBody(metrics(ownedProduct(categoryId, 5000, "240", "g"))));
	}

	@Test
	@DisplayName("ROC-138: 테스트 상품에 전체 중량이 없거나(V8 전 승인), 단위가 카테고리와 다르거나, 세부 카테고리가 아니면 pricePosition은 null이다")
	void nullWithoutComparableProduct() throws Exception {
		int categoryId = pieCake("g");
		UUID companyId = this.data.insertCompany();
		TestProduct withoutAmount = this.data.insertListedProduct(companyId, LISTED_AT, categoryId, 5000, null, null);
		Owned otherUnit = ownedProduct(categoryId, 5000, "240", "ml");
		int topCategory = this.jdbc.queryForObject("insert into category (depth, name, \"naverCategoryCode\") values (1, ?, 'T-' || gen_random_uuid()) returning id",
				Integer.class, "가격위치-대분류-" + UUID.randomUUID());
		Owned notLeaf = ownedProduct(topCategory, 5000, "240", "g");

		assertNullPosition(okBody(metrics(new Owned(companyId, withoutAmount))));
		assertNullPosition(okBody(metrics(otherUnit)));
		assertNullPosition(okBody(metrics(notLeaf)));
	}

	@Test
	@DisplayName("ROC-138: 대시보드 pricePosition의 중앙값·25%·75% 값은 같은 카테고리의 가격 통계 API(ROC-123) 값과 같다")
	void matchesPriceStatsApi() throws Exception {
		// 다른 테스트와 섞이지 않게 이 테스트만의 카테고리를 쓴다. 대시보드를 먼저 부르고, 행을 저장할 수 있는 가격 통계 API를 뒤에 부른다
		int categoryId = pieCake("g");
		Owned owned = ownedProduct(categoryId, 5000, "240", "g");

		Map<String, Object> position = JsonPath.read(okBody(metrics(owned)), "$.proposed.pricePosition");
		MvcResult statsResult = this.mvc.perform(get("/api/v1/categories/" + categoryId + "/price-stats").header(
				HttpHeaders.AUTHORIZATION,
				"Bearer " + this.tokens.issueAccessToken(owned.companyId(), AccountRole.COMPANY)))
			.andReturn();
		Map<String, Object> stats = JsonPath.read(okBody(statsResult), "$");

		assertThat(stats).containsEntry("status", "ok").containsEntry("amountUnit", position.get("amountUnit"));
		for (String price : new String[] { "medianPrice", "p25Price", "p75Price" }) {
			assertThat(position.get(price)).as(price).isEqualTo(stats.get(price));
		}
	}

	// ===== 도우미 =====

	/** 파이/케익 표본 13개가 있는 세부 카테고리. 단위가 ml이면 표본도 ml이다. */
	private int pieCake(String amountUnit) {
		int categoryId = this.data.insertLeafCategory(amountUnit);
		for (int[] sample : PIE_CAKE) {
			this.data.insertExistingProduct(categoryId, sample[0], BigDecimal.valueOf(sample[1]), amountUnit);
		}
		return categoryId;
	}

	private static void assertNullPosition(String body) {
		assertThat((Map<String, Object>) JsonPath.read(body, "$.proposed")).as(body).containsKey("pricePosition");
		assertThat((Object) JsonPath.read(body, "$.proposed.pricePosition")).as(body).isNull();
	}

	private Owned ownedProduct(int categoryId, int price, String totalAmount, String amountUnit) {
		UUID companyId = this.data.insertCompany();
		return new Owned(companyId, this.data.insertListedProduct(companyId, LISTED_AT, categoryId, price,
				new BigDecimal(totalAmount), amountUnit));
	}

	/** 소유 기업의 토큰으로 지표를 조회한다. params는 이름, 값, 이름, 값… 순서. */
	private MvcResult metrics(Owned owned, String... params) throws Exception {
		var request = get("/api/v1/company/products/" + owned.product().id() + "/metrics").header(
				HttpHeaders.AUTHORIZATION,
				"Bearer " + this.tokens.issueAccessToken(owned.companyId(), AccountRole.COMPANY));
		for (int i = 0; i < params.length; i += 2) {
			request.param(params[i], params[i + 1]);
		}
		return this.mvc.perform(request).andReturn();
	}

	/**
	 * 응답 원문에서 {@code prefixRegex}(정규식) 바로 뒤에 오는 숫자의 원문. 숫자로 읽지 않고 원문을 보므로 0.118을 기대할 때 0.1180이 통과하지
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
