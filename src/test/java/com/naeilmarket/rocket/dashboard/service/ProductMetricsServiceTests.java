package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.naeilmarket.rocket.category.entity.Category;
import com.naeilmarket.rocket.category.persistence.CategoryPriceStatQuery;
import com.naeilmarket.rocket.category.persistence.CategoryRepository;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Segments;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.CategoryBaselineCounts;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.CoreCounts;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.PriceRatingCounts;
import com.naeilmarket.rocket.product.entity.Product;
import com.naeilmarket.rocket.product.persistence.ProductRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 지표 서비스의 설정 검사(ROC-135)와 고객군 쿼리 호출 여부(ROC-136), 주 칸 추이·수집 점검 쿼리 호출 여부(ROC-138). 쿼리는 목으로 바꿔 SQL을
 * 부르는지만 본다. 값 계산은 API 테스트가 본다.
 */
class ProductMetricsServiceTests {

	/** 진열 2026-10-26 10:00 KST, 오늘 2026-11-08 12:00 KST. 운영 기간 10-26 ~ 11-08. */
	private static final Instant LISTED_AT = Instant.parse("2026-10-26T01:00:00Z");

	private static final Instant NOW = Instant.parse("2026-11-08T03:00:00Z");

	private static final Instant RANGE_START = Instant.parse("2026-10-25T15:00:00Z");

	private static final Instant RANGE_END = Instant.parse("2026-11-08T15:00:00Z");

	private final UUID companyId = UUID.randomUUID();

	private final UUID productId = UUID.randomUUID();

	private final ProductMetricsQuery query = mock(ProductMetricsQuery.class);

	private final CategoryRepository categories = mock(CategoryRepository.class);

	private final CategoryPriceStatQuery priceStats = mock(CategoryPriceStatQuery.class);

	/** 직전 칸 노출 집계(ROC-138)가 부르는 core SQL은 따로 정하지 않은 범위면 0건이다. 범위를 정한 stub이 이 기본값을 덮는다. */
	@BeforeEach
	void stubCoreWithNoEventsByDefault() {
		when(this.query.countCore(any(), any(), any())).thenReturn(CoreCounts.NONE);
		// 가격 평가 분포(ROC-317) SQL도 따로 정하지 않은 범위면 평가 0건이다. 목은 record를 null로 돌려주므로 기본값을 둔다
		when(this.query.countPriceRatings(any(), any(), any())).thenReturn(PriceRatingCounts.NONE);
	}

	@ParameterizedTest(name = "[{index}] {0}")
	@ValueSource(strings = { "PT0S", "-PT1H" })
	@DisplayName("ROC-135: 전환 기간이 0 이하면 서비스를 만들 수 없다")
	void rejectsNonPositiveConversionWindow(String window) {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new ProductMetricsService(null, null, Clock.systemUTC(), Duration.parse(window),
					new SmallSampleRule(30), null, null, null, null, null));
	}

	@Test
	@DisplayName("ROC-136: 데이터 없음(기간 안 조회·구매 0건)이면 고객군 SQL을 부르지 않고 segments는 세 배열이 빈 객체다")
	void noDataSkipsSegmentsQuery() {
		when(this.query.countCore(this.productId, RANGE_START, RANGE_END)).thenReturn(new CoreCounts(0, 0, 0, 0, 0, 0));

		ProductMetricsResponse response = service().metrics(owner(), this.productId, null, null, null);

		assertThat(response.segments()).isEqualTo(Segments.EMPTY);
		verify(this.query, never()).countSegments(any(), any(), any());
	}

	@Test
	@DisplayName("ROC-136: 운영 기간과 겹치지 않는 요청이면 고객군 SQL을 부르지 않고 segments는 세 배열이 빈 객체다")
	void noOverlapSkipsSegmentsQuery() {
		ProductMetricsResponse response = service().metrics(owner(), this.productId, "2026-10-01", "2026-10-20", null);

		assertThat(response.segments()).isEqualTo(Segments.EMPTY);
		verify(this.query, never()).countCore(any(), any(), any());
		verify(this.query, never()).countSegments(any(), any(), any());
	}

	@Test
	@DisplayName("ROC-136: 데이터가 있으면 고객군 SQL을 계산 기간(운영 기간과 겹친 KST 날짜 범위)으로 한 번 부른다")
	void dataQueriesSegmentsOnceWithCountedRange() {
		when(this.query.countCore(this.productId, RANGE_START, RANGE_END)).thenReturn(new CoreCounts(1, 0, 1, 0, 0, 0));
		when(this.query.countTrend(any(), any(), any(), any(), any())).thenReturn(List.of());
		when(this.query.countSegments(this.productId, RANGE_START, RANGE_END)).thenReturn(List.of());

		ProductMetricsResponse response = service().metrics(owner(), this.productId, "2026-10-01", "2026-11-30", null);

		verify(this.query).countSegments(this.productId, RANGE_START, RANGE_END);
		assertThat(response.segments().ageGroup()).hasSize(5);
	}

	@Test
	@DisplayName("ROC-138: unit=day면 기간 추이 판정용 주 칸 추이 SQL을 같은 기간으로 한 번 더 부른다")
	void dayUnitQueriesWeekTrendOnceMore() {
		when(this.query.countCore(this.productId, RANGE_START, RANGE_END)).thenReturn(new CoreCounts(1, 0, 1, 0, 0, 0));
		when(this.query.countTrend(any(), any(), any(), any(), any())).thenReturn(List.of());
		when(this.query.countSegments(any(), any(), any())).thenReturn(List.of());

		service().metrics(owner(), this.productId, null, null, "day");

		verify(this.query).countTrend(this.productId, RANGE_START, RANGE_END, MetricsUnit.DAY, Duration.ofDays(7));
		verify(this.query).countTrend(this.productId, RANGE_START, RANGE_END, MetricsUnit.WEEK, Duration.ofDays(7));
	}

	@Test
	@DisplayName("ROC-138: unit=week면 이미 센 주 칸 추이를 판정에 쓰고 추이 SQL을 한 번만 부른다")
	void weekUnitReusesTrend() {
		when(this.query.countCore(this.productId, RANGE_START, RANGE_END)).thenReturn(new CoreCounts(1, 0, 1, 0, 0, 0));
		when(this.query.countTrend(any(), any(), any(), any(), any())).thenReturn(List.of());
		when(this.query.countSegments(any(), any(), any())).thenReturn(List.of());

		service().metrics(owner(), this.productId, null, null, "week");

		verify(this.query, times(1)).countTrend(any(), any(), any(), any(), any());
	}

	@Test
	@DisplayName("ROC-138: 데이터 없음이면 추이·수집 점검 SQL을 부르지 않고 proposed는 판정 카드 3장이 있는 객체다")
	void noDataSkipsTrendAndCollectionCheck() {
		when(this.query.countCore(this.productId, RANGE_START, RANGE_END)).thenReturn(new CoreCounts(0, 0, 0, 0, 3, 0));

		ProductMetricsResponse response = service().metrics(owner(), this.productId, null, null, "day");

		verify(this.query, never()).countTrend(any(), any(), any(), any(), any());
		verify(this.query, never()).countBuyersWithoutView(any(), any(), any());
		assertThat(response.proposed().judgements()).hasSize(5);
		assertThat(response.proposed().impression().uniqueImpressed()).isEqualTo(3);
		assertThat(response.proposed().impression().viewRate().toString()).isEqualTo("0");
	}

	@Test
	@DisplayName("ROC-138: 고유 구매자가 없으면 수집 점검 SQL을 부르지 않고, 있으면 계산 기간으로 한 번 부른다")
	void collectionCheckOnlyWithBuyers() {
		when(this.query.countTrend(any(), any(), any(), any(), any())).thenReturn(List.of());
		when(this.query.countSegments(any(), any(), any())).thenReturn(List.of());
		when(this.query.countCore(this.productId, RANGE_START, RANGE_END)).thenReturn(new CoreCounts(1, 0, 1, 0, 0, 0));

		service().metrics(owner(), this.productId, null, null, "week");

		verify(this.query, never()).countBuyersWithoutView(any(), any(), any());

		when(this.query.countCore(this.productId, RANGE_START, RANGE_END)).thenReturn(new CoreCounts(1, 1, 1, 1, 0, 0));

		service().metrics(owner(), this.productId, null, null, "week");

		verify(this.query).countBuyersWithoutView(this.productId, RANGE_START, RANGE_END);
	}

	@Test
	@DisplayName("ROC-138: 일 단위 직전 칸(11-07)의 노출 집계는 core SQL을 그 날짜 범위로 한 번 더 불러 previous.viewRate에 싣는다")
	void dayUnitQueriesPreviousCellCore() {
		when(this.query.countCore(this.productId, RANGE_START, RANGE_END)).thenReturn(new CoreCounts(1, 0, 1, 0, 8, 4));
		when(this.query.countTrend(any(), any(), any(), any(), any())).thenReturn(List.of());
		when(this.query.countSegments(any(), any(), any())).thenReturn(List.of());
		// 추이 마지막 칸은 11-08이고 직전 칸은 11-07(KST 11-07 00:00 ~ 11-08 00:00)
		Instant previousStart = Instant.parse("2026-11-06T15:00:00Z");
		Instant previousEnd = Instant.parse("2026-11-07T15:00:00Z");
		when(this.query.countCore(this.productId, previousStart, previousEnd))
			.thenReturn(new CoreCounts(2, 0, 2, 0, 4, 1));

		ProductMetricsResponse response = service().metrics(owner(), this.productId, null, null, "day");

		verify(this.query).countCore(this.productId, previousStart, previousEnd);
		assertThat(response.proposed().previous().viewRate().toString()).isEqualTo("0.25");
		assertThat(response.proposed().impression().viewRate().toString()).isEqualTo("0.5");
	}

	@Test
	@DisplayName("ROC-138: 주 단위 직전 칸(10-26 주)의 노출 집계는 칸의 실제 범위(10-26~11-01)로 부르고, 그 칸의 고유 노출자가 0명이면 viewRate는 null이다")
	void weekUnitQueriesPreviousCellCoreAndNullWithoutImpressions() {
		when(this.query.countCore(this.productId, RANGE_START, RANGE_END)).thenReturn(new CoreCounts(1, 0, 1, 0, 8, 4));
		when(this.query.countTrend(any(), any(), any(), any(), any())).thenReturn(List.of());
		when(this.query.countSegments(any(), any(), any())).thenReturn(List.of());
		// 마지막 칸은 11-02 주이고 직전 칸은 10-26 주(KST 10-26 00:00 ~ 11-02 00:00)
		Instant previousStart = Instant.parse("2026-10-25T15:00:00Z");
		Instant previousEnd = Instant.parse("2026-11-01T15:00:00Z");
		when(this.query.countCore(this.productId, previousStart, previousEnd))
			.thenReturn(new CoreCounts(2, 0, 2, 0, 0, 0));

		ProductMetricsResponse response = service().metrics(owner(), this.productId, null, null, "week");

		verify(this.query).countCore(this.productId, previousStart, previousEnd);
		assertThat(response.proposed().previous().viewRate()).isNull();
		assertThat(response.proposed().previous().uniqueViewers()).isZero();
	}

	@Test
	@DisplayName("ROC-138: 추이 칸이 1개면 직전 칸이 없어 core SQL을 한 번만 부르고 previous는 null이다")
	void singleCellDoesNotQueryPreviousCell() {
		when(this.query.countCore(this.productId, Instant.parse("2026-11-07T15:00:00Z"), RANGE_END))
			.thenReturn(new CoreCounts(1, 0, 1, 0, 1, 1));
		when(this.query.countTrend(any(), any(), any(), any(), any())).thenReturn(List.of());
		when(this.query.countSegments(any(), any(), any())).thenReturn(List.of());

		ProductMetricsResponse response = service().metrics(owner(), this.productId, "2026-11-08", "2026-11-08", "day");

		verify(this.query, times(1)).countCore(any(), any(), any());
		assertThat(response.proposed().previous()).isNull();
	}

	@Test
	@DisplayName("ROC-138: 테스트 상품에 전체 중량이 없으면(V8 전 승인) 카테고리·가격 통계를 읽지 않고 pricePosition은 null이다")
	void noTotalAmountSkipsPriceStats() {
		when(this.query.countCore(this.productId, RANGE_START, RANGE_END)).thenReturn(new CoreCounts(0, 0, 0, 0, 0, 0));

		ProductMetricsResponse response = service().metrics(owner(), this.productId, null, null, null);

		assertThat(response.proposed().pricePosition()).isNull();
		verify(this.categories, never()).findById(any());
		verify(this.priceStats, never()).compute(anyInt(), anyInt());
	}

	// ===== 카테고리 비교(ROC-199) =====

	private static final int CATEGORY_ID = 7;

	private void leafCategory(boolean leaf) {
		Category category = mock(Category.class);
		when(category.isLeaf()).thenReturn(leaf);
		when(category.getName()).thenReturn("파이/케익");
		when(this.categories.findById(CATEGORY_ID)).thenReturn(Optional.of(category));
	}

	@Test
	@DisplayName("ROC-199: 세부 카테고리 상품이면 카테고리 비교 SQL을 계산 기간(운영 기간과 겹친 KST 날짜 범위)과 요청 기업으로 한 번 부르고 기존·테스트 평균을 싣는다")
	void leafCategoryQueriesBaselineOnceWithCountedRange() {
		leafCategory(true);
		when(this.query.countCore(this.productId, RANGE_START, RANGE_END)).thenReturn(new CoreCounts(1, 0, 40, 10, 0, 0));
		when(this.query.countTrend(any(), any(), any(), any(), any())).thenReturn(List.of());
		when(this.query.countSegments(any(), any(), any())).thenReturn(List.of());
		when(this.query.countCategoryBaseline(CATEGORY_ID, this.companyId, RANGE_START, RANGE_END))
			.thenReturn(new CategoryBaselineCounts(100, 20, 50, 10, 2));

		ProductMetricsResponse response = service(CATEGORY_ID).metrics(owner(), this.productId, null, null, "week");

		verify(this.query, times(1)).countCategoryBaseline(CATEGORY_ID, this.companyId, RANGE_START, RANGE_END);
		assertThat(response.proposed().categoryBaseline().categoryName()).isEqualTo("파이/케익");
		assertThat(response.proposed().categoryBaseline().conversionRate().toString()).isEqualTo("0.2");
		assertThat(response.proposed().categoryBaseline().testProducts().uniqueViewers()).isEqualTo(50);
	}

	@Test
	@DisplayName("ROC-199: 다른 기업이 2곳 미만이면 testProducts는 null이다")
	void fewerThanTwoCompaniesOmitsTestProducts() {
		leafCategory(true);
		when(this.query.countCore(this.productId, RANGE_START, RANGE_END)).thenReturn(new CoreCounts(1, 0, 40, 10, 0, 0));
		when(this.query.countTrend(any(), any(), any(), any(), any())).thenReturn(List.of());
		when(this.query.countSegments(any(), any(), any())).thenReturn(List.of());
		when(this.query.countCategoryBaseline(CATEGORY_ID, this.companyId, RANGE_START, RANGE_END))
			.thenReturn(new CategoryBaselineCounts(100, 20, 50, 10, 1));

		ProductMetricsResponse response = service(CATEGORY_ID).metrics(owner(), this.productId, null, null, "week");

		assertThat(response.proposed().categoryBaseline().testProducts()).isNull();
		assertThat(response.proposed().categoryBaseline().uniqueViewers()).isEqualTo(100);
	}

	@Test
	@DisplayName("ROC-199: 데이터 없음(이 상품 조회·구매 0건)이어도 운영 기간과 겹치면 카테고리 비교 SQL을 부른다(기존 평균은 이 상품 데이터와 무관하다)")
	void noDataStillQueriesBaseline() {
		leafCategory(true);
		when(this.query.countCategoryBaseline(CATEGORY_ID, this.companyId, RANGE_START, RANGE_END))
			.thenReturn(new CategoryBaselineCounts(100, 50, 0, 0, 0));

		ProductMetricsResponse response = service(CATEGORY_ID).metrics(owner(), this.productId, null, null, "week");

		assertThat(response.proposed().categoryBaseline().conversionRate().toString()).isEqualTo("0.5");
		assertThat(response.proposed().categoryBaseline().ratio()).isNull();
	}

	@Test
	@DisplayName("ROC-199: 운영 기간과 겹치지 않거나 세부 카테고리가 아니거나 카테고리가 없으면 카테고리 비교 SQL을 부르지 않고 categoryBaseline은 null이다")
	void skipsBaselineQuery() {
		leafCategory(false);

		ProductMetricsResponse noOverlap = service(CATEGORY_ID).metrics(owner(), this.productId, "2026-10-01",
				"2026-10-20", null);
		ProductMetricsResponse notLeaf = service(CATEGORY_ID).metrics(owner(), this.productId, null, null, null);
		ProductMetricsResponse noCategory = service(null).metrics(owner(), this.productId, null, null, null);

		verify(this.query, never()).countCategoryBaseline(anyInt(), any(), any(), any());
		assertThat(noOverlap.proposed().categoryBaseline()).isNull();
		assertThat(notLeaf.proposed().categoryBaseline()).isNull();
		assertThat(noCategory.proposed().categoryBaseline()).isNull();
		assertThat(notLeaf.proposed().judgements().get(1).judgement().code()).isEqualTo("insufficient");
	}

	@Test
	@DisplayName("ROC-317: 가격 평가 분포 SQL은 고른 기간(운영 기간과 겹친 부분)으로 한 번 부르고, 센 값으로 priceSurvey를 만든다")
	void priceSurveyQueriesCountedRangeOnce() {
		when(this.query.countCore(this.productId, RANGE_START, RANGE_END)).thenReturn(new CoreCounts(1, 0, 40, 10, 0, 0));
		when(this.query.countTrend(any(), any(), any(), any(), any())).thenReturn(List.of());
		when(this.query.countSegments(any(), any(), any())).thenReturn(List.of());
		when(this.query.countPriceRatings(this.productId, RANGE_START, RANGE_END))
			.thenReturn(new PriceRatingCounts(3, 5, 2));

		ProductMetricsResponse response = service().metrics(owner(), this.productId, null, null, "week");

		verify(this.query, times(1)).countPriceRatings(any(), any(), any());
		assertThat(response.proposed().priceSurvey().responses()).isEqualTo(10);
		assertThat(response.proposed().priceSurvey().expensiveRate().toString()).isEqualTo("0.3");
		assertThat(response.proposed().priceSurvey().smallSample()).isTrue();
	}

	@Test
	@DisplayName("ROC-317: 데이터 없음(이 상품 조회·구매 0건)이어도 운영 기간과 겹치면 가격 평가 분포 SQL을 부른다(평가는 주문 시각으로 센다)")
	void priceSurveyNoDataStillQueries() {
		when(this.query.countPriceRatings(this.productId, RANGE_START, RANGE_END))
			.thenReturn(new PriceRatingCounts(0, 1, 0));

		ProductMetricsResponse response = service().metrics(owner(), this.productId, null, null, "week");

		verify(this.query, times(1)).countPriceRatings(this.productId, RANGE_START, RANGE_END);
		assertThat(response.proposed().priceSurvey().fairCount()).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-317: 운영 기간과 겹치지 않으면 가격 평가 분포 SQL을 부르지 않고 priceSurvey는 응답 없음 모양이다")
	void priceSurveyNoOverlapSkipsQuery() {
		ProductMetricsResponse response = service().metrics(owner(), this.productId, "2026-10-01", "2026-10-20", null);

		verify(this.query, never()).countPriceRatings(any(), any(), any());
		assertThat(response.proposed().priceSurvey().responses()).isZero();
		assertThat(response.proposed().priceSurvey().expensiveRate()).isNull();
		assertThat(response.proposed().priceSurvey().smallSample()).isTrue();
	}

	private ProductMetricsService service() {
		return service(null);
	}

	/** @param categoryId 테스트 상품의 카테고리. {@code null}이면 카테고리가 없는 상품(카테고리 비교 없음)이다 */
	private ProductMetricsService service(Integer categoryId) {
		Product product = mock(Product.class);
		when(product.getId()).thenReturn(this.productId);
		when(product.getCategoryId()).thenReturn(categoryId);
		when(product.getCompanyId()).thenReturn(this.companyId);
		when(product.getListedAt()).thenReturn(LISTED_AT);
		ProductRepository products = mock(ProductRepository.class);
		when(products.findById(this.productId)).thenReturn(Optional.of(product));
		SmallSampleRule smallSample = new SmallSampleRule(30);
		return new ProductMetricsService(products, this.query, Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofDays(7),
				smallSample, new ProposedMetricsBuilder(smallSample, 100, new BigDecimal("1.2"), new BigDecimal("0.01"),
						new BigDecimal("0.15")),
				new CollectionCheckRule(new BigDecimal("0.1")), this.categories, this.priceStats,
				new PriceSurveyRule(30));
	}

	private AuthenticatedAccount owner() {
		return new AuthenticatedAccount(this.companyId, AccountRole.COMPANY);
	}

}
