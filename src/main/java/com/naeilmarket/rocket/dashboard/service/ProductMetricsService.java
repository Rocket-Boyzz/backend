package com.naeilmarket.rocket.dashboard.service;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.category.entity.Category;
import com.naeilmarket.rocket.category.persistence.CategoryPriceStatQuery;
import com.naeilmarket.rocket.category.persistence.CategoryRepository;
import com.naeilmarket.rocket.category.service.CategoryPriceStatService;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Segments;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.TrendPoint;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.CategoryBaselineCounts;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.CoreCounts;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.PriceRatingCounts;
import com.naeilmarket.rocket.product.entity.Product;
import com.naeilmarket.rocket.product.persistence.ProductRepository;

/**
 * 상품·기간별 핵심 지표, 일·주 추이, 고객군, 소표본 여부, 서버 판정(API 명세서 §10, FR-032~036, BR-007~010, 지표 정의 초안 ROC-157, ADR
 * 2026-11-02-dashboard-core-metrics·2026-11-02-dashboard-trend·2026-11-02-dashboard-segments·2026-11-02-dashboard-small-sample·
 * 2026-11-03-dashboard-judgements·2026-11-12-price-survey).
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>확인 순서: 기업 아님 403 {@code FORBIDDEN}(경로 규칙이 먼저 거른다) → 상품 없음 404 {@code PRODUCT_NOT_FOUND} → 다른 기업 상품·기업과
 * 연결되지 않은 기존 상품 403 {@code FORBIDDEN_COMPANY} → 날짜 형식·순서 400 {@code INVALID_RANGE} → {@code unit} 400
 * {@code INVALID_INPUT}. 소유 확인이 입력 검증보다 먼저라 남의 상품에는 쿼리 값과 관계없이 403이다.</li>
 * <li>상품 상태로 막지 않는다. 내린(hidden) 상품도 소유 기업은 이미 수집된 지표를 본다(FR-048).</li>
 * <li>기간은 Asia/Seoul 날짜로 양 끝을 포함한다. 생략한 쪽은 운영 기간(진열일 ~ 오늘, 내린 상품은 내린 날 = {@code hiddenAt}의 KST 날짜.
 * ROC-178)의 시작·끝으로 채우고, 운영 기간과 겹치는 부분만 센다. 겹치는 날이 없으면 데이터 없음 모양(core 0, conversionRate null)이다.</li>
 * <li>전환율은 서버가 계산한다({@link ConversionRate}).</li>
 * <li>추이({@code trend})는 계산한 기간을 {@code unit} 칸으로 나눈다({@link TrendCells}). 데이터 없음(기간 안 조회·구매 0건)이거나 운영 기간과
 * 겹치지 않으면 빈 배열이다. 추이의 {@code uniqueBuyers}는 "전환한 조회자"라 {@code core.uniqueBuyers}(기간 안 구매자)와 뜻이 다르다.</li>
 * <li>고객군({@code segments})은 core와 같은 산식을 이벤트 행의 연령대·성별별로 센다({@link SegmentCells}). 데이터 없음이거나 운영 기간과
 * 겹치지 않으면 고객군 SQL을 부르지 않고 세 배열이 빈 객체다.</li>
 * <li>소표본({@code smallSample})은 상품 전체({@code core})·추이 칸·고객군 칸마다 따로 {@link SmallSampleRule}로 판단한다. 데이터 없음이면
 * {@code core.smallSample}은 {@code true}다(고유 조회자 0명).</li>
 * <li>서버 판정({@code proposed}, ROC-138)은 {@link ProposedMetricsBuilder}가 이미 센 값으로 만든다. 기간 추이 판정은 늘 주 칸으로 하므로
 * {@code unit=day}이고 데이터가 있으면 주 칸 추이 SQL을 한 번 더 부른다.</li>
 * <li>수집 점검(ROC-138): 데이터가 있고 고유 구매자가 있으면 조회 없는 구매자를 세서 비율이 기준({@link CollectionCheckRule})을 넘을 때 WARN
 * 로그만 남긴다. 응답에 넣지 않고, 로그에는 상품 ID·기간·비율·건수만 쓴다(소비자 ID 등 개인 단위 값 없음).</li>
 * <li>가격 위치({@code proposed.pricePosition}, ROC-138)는 조회 기간·이벤트와 관계없이 상품의 현재 가격·중량과 카테고리 가격 통계로
 * 계산한다({@link PricePositionCalculator}). 통계는 ROC-123의 저장하지 않는 계산 쿼리({@link CategoryPriceStatQuery#compute})를 같은
 * 트랜잭션에서 부른다. 저장할 수 있는 {@link CategoryPriceStatService#get}은 부르지 않는다(이 트랜잭션은 읽기 전용).</li>
 * <li>직전 칸 노출 대비 조회율({@code proposed.previous.viewRate}, ROC-138): 추이 칸이 2개 이상이면 core SQL을 직전 칸의 날짜 범위
 * ({@link TrendCells#cellRange})로 한 번 더 부른다. 칸이 2개 미만이면 부르지 않고 {@code previous}도 {@code null}이다.</li>
 * <li>카테고리 비교({@code proposed.categoryBaseline}, ROC-199)는 세부 카테고리 상품이고 고른 기간이 운영 기간과 겹칠 때 카테고리 비교 SQL을 한 번 부른다
 * ({@link ProductMetricsQuery#countCategoryBaseline}). 이 상품의 데이터가 없어도 부른다. 비교 상품의 이벤트는 같은 트랜잭션에서 읽고, 응답에는 합으로 만든 평균만 싣는다.</li>
 * <li>가격 평가 분포({@code proposed.priceSurvey}, ROC-317, FR-039)는 고른 기간이 운영 기간과 겹칠 때 가격 평가 SQL을 한 번 부른다
 * ({@link ProductMetricsQuery#countPriceRatings}). 이 상품의 이벤트가 없어도 부른다(평가는 주문 시각 기준이라 이벤트 유무와 관계없다). 겹치지 않으면 부르지 않고
 * 응답 없음 모양(수 0·비율 {@code null}·소표본 {@code true})이다. 기간 기준은 평가 제출 시각이 아니라 주문 시각({@code virtualOrder."createdAt"})이고, 응답 단위는 평가 행
 * 수다({@link PriceSurveyRule}). 판정 카드와 AI 입력에는 쓰지 않는다.</li>
 * <li>지표 SQL은 최대 9개다(상품·카테고리 조회 제외: core, trend, 주 칸 trend(unit=day이고 데이터가 있을 때), 직전 칸 core(추이 칸 2개 이상),
 * segments, 수집 점검(고유 구매자가 있을 때), 카테고리 비교(세부 카테고리), 가격 평가 분포(운영 기간과 겹칠 때), 가격 통계 계산(테스트 상품에 중량이 있고 세부 카테고리·같은
 * 단위일 때)). 대시보드 지표 API 3초(NFR-010).</li>
 * </ul>
 */
@Service
public class ProductMetricsService {

	/** 수집 기준 문구(API 명세서 §10 응답 예). 화면이 그대로 보인다. */
	static final String COLLECTION_BASIS = "로그인한 소비자의 상세 조회·가상 구매";

	private static final Logger logger = LoggerFactory.getLogger(ProductMetricsService.class);

	private final ProductRepository products;

	private final ProductMetricsQuery query;

	private final Clock clock;

	private final Duration trendConversionWindow;

	private final SmallSampleRule smallSample;

	private final ProposedMetricsBuilder proposed;

	private final CollectionCheckRule collectionCheck;

	private final CategoryRepository categories;

	private final CategoryPriceStatQuery priceStats;

	private final PriceSurveyRule priceSurvey;

	/**
	 * @param trendConversionWindow 추이의 전환 기간(초안 3.4절, 기본 7일). 칸 안 첫 조회 시각 이상, 첫 조회 + 이 기간 미만의 구매를 전환으로
	 * 본다
	 * @param smallSample 소표본 판정(ROC-137). 기준값은 설정 {@code rocket.dashboard.small-sample-viewers}
	 * @param proposed 서버 판정 묶음(ROC-138)
	 * @param collectionCheck 수집 점검 기준(ROC-138)
	 * @param categories 테스트 상품 카테고리(가격 위치, ROC-138). 읽기만 한다
	 * @param priceStats 카테고리 가격 통계 계산(ROC-123). 저장하지 않는 {@code compute}만 부른다
	 * @param priceSurvey 가격 평가 분포(ROC-317). 기준값은 설정 {@code rocket.dashboard.small-sample-price-ratings}
	 */
	public ProductMetricsService(ProductRepository products, ProductMetricsQuery query, Clock clock,
			@Value("${rocket.dashboard.trend-conversion-window}") Duration trendConversionWindow,
			SmallSampleRule smallSample, ProposedMetricsBuilder proposed, CollectionCheckRule collectionCheck,
			CategoryRepository categories, CategoryPriceStatQuery priceStats, PriceSurveyRule priceSurvey) {
		if (trendConversionWindow == null || trendConversionWindow.isNegative() || trendConversionWindow.isZero()) {
			throw new IllegalArgumentException(
					"rocket.dashboard.trend-conversion-window는 0보다 큰 기간이어야 한다: " + trendConversionWindow);
		}
		this.products = products;
		this.query = query;
		this.clock = clock;
		this.trendConversionWindow = trendConversionWindow;
		this.smallSample = smallSample;
		this.proposed = proposed;
		this.collectionCheck = collectionCheck;
		this.categories = categories;
		this.priceStats = priceStats;
		this.priceSurvey = priceSurvey;
	}

	/**
	 * 자사 상품의 핵심 지표, 추이, 고객군, 서버 판정.
	 * @param from 시작일 {@code YYYY-MM-DD}(KST, 포함). 비어 있으면 운영 기간 시작(진열일)
	 * @param to 종료일 {@code YYYY-MM-DD}(KST, 포함). 비어 있으면 운영 기간 끝(오늘, 내린 상품은 내린 날 = {@code hiddenAt}의 KST 날짜)
	 * @param unit {@code day}(비어 있으면)·{@code week}. 추이 칸의 단위이고 응답 {@code range.unit}에 돌려준다
	 * @throws BusinessException 401 {@code UNAUTHORIZED}, 403 {@code FORBIDDEN}, 404 {@code PRODUCT_NOT_FOUND}, 403
	 * {@code FORBIDDEN_COMPANY}, 400 {@code INVALID_RANGE}, 400 {@code INVALID_INPUT}
	 */
	// core·trend·직전 칸 core·segments·수집 점검·카테고리 비교 쿼리가 같은 스냅샷을 보게 해 칸별 views·purchases의 합과 고객군 축별 고유 수의 합이 core와 어긋나지 않게 한다
	// (READ COMMITTED면 쿼리 사이에 들어온 이벤트가 한쪽에만 잡힐 수 있다). 읽기 전용이라 PostgreSQL REPEATABLE READ에서 직렬화 실패가 나지
	// 않는다.
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ProductMetricsResponse metrics(AuthenticatedAccount account, UUID productId, String from, String to,
			String unit) {
		Ownership.requireCompany(account);
		Product product = this.products.findById(productId)
			.orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_NOT_FOUND));
		// 기존 상품은 companyId가 NULL이라 여기서 FORBIDDEN_COMPANY로 거부된다.
		Ownership.requireOwnedBy(account, product.getCompanyId());

		KstDateRange operating = KstDateRange.operatingPeriod(product.getListedAt(), product.getHiddenAt(),
				this.clock.instant());
		KstDateRange requested = RequestedPeriod.resolve(from, to, operating);
		MetricsUnit metricsUnit = parseUnit(unit);

		Optional<KstDateRange> counted = operating.intersect(requested);
		CoreCounts counts = counted
			.map((range) -> this.query.countCore(product.getId(), range.startInclusive(), range.endExclusive()))
			.orElse(CoreCounts.NONE);
		Optional<KstDateRange> withEvents = counted.filter((range) -> counts.hasEvents());
		List<TrendPoint> trend = withEvents.map((range) -> trend(product, range, metricsUnit)).orElse(List.of());
		List<TrendPoint> weekTrend = (metricsUnit == MetricsUnit.WEEK) ? trend
				: withEvents.map((range) -> trend(product, range, MetricsUnit.WEEK)).orElse(List.of());
		CoreCounts previousCounts = withEvents.map((range) -> previousCellCounts(product, range, metricsUnit, trend))
			.orElse(CoreCounts.NONE);
		Optional<Category> category = (product.getCategoryId() != null)
				? this.categories.findById(product.getCategoryId()) : Optional.empty();
		// 카테고리 비교는 이 상품의 데이터와 관계없이 고른 기간이 운영 기간과 겹치면 낸다(데이터 없음이어도 기존 평균은 참고가 된다)
		CategoryComparison comparison = counted.map((range) -> categoryComparison(product, category, range))
			.orElse(null);
		// 가격 평가 분포(ROC-317)도 이 상품의 데이터와 관계없이 고른 기간이 운영 기간과 겹치면 센다(평가는 주문 시각 기준이라 이벤트 유무를 보지 않는다)
		PriceRatingCounts priceRatings = counted
			.map((range) -> this.query.countPriceRatings(product.getId(), range.startInclusive(), range.endExclusive()))
			.orElse(PriceRatingCounts.NONE);
		Segments segments = withEvents.map((range) -> segments(product, range)).orElse(Segments.EMPTY);
		withEvents.ifPresent((range) -> checkCollection(product, range, counts));
		KstDateRange shown = counted.orElse(requested);

		return new ProductMetricsResponse(product.getId(),
				new ProductMetricsResponse.Range(shown.from(), shown.to(), metricsUnit.value(),
						KstDateRange.ZONE.getId()),
				new ProductMetricsResponse.CollectionInfo(product.getListedAt(), COLLECTION_BASIS),
				new ProductMetricsResponse.Core(counts.views(), counts.purchases(), counts.uniqueViewers(),
						counts.uniqueBuyers(), this.smallSample.isSmallSample(counts.uniqueViewers())),
				ConversionRate.of(counts.uniqueBuyers(), counts.uniqueViewers()), trend, segments,
				this.proposed.build(counts, previousCounts, comparison, trend, weekTrend, segments,
						priceReading(product, category), this.priceSurvey.survey(priceRatings)));
	}

	private List<TrendPoint> trend(Product product, KstDateRange range, MetricsUnit unit) {
		return TrendCells.fill(range, unit, this.query.countTrend(product.getId(), range.startInclusive(),
				range.endExclusive(), unit, this.trendConversionWindow), this.smallSample);
	}

	/**
	 * 직전 칸(응답 {@code trend}의 끝에서 두 번째 칸, ROC-138)의 노출 집계. 칸별 노출 집계 SQL이 따로 없어 기간 전체와 같은 core SQL
	 * ({@link ProductMetricsQuery#countCore})을 칸의 실제 날짜 범위({@link TrendCells#cellRange}, 기간 경계에 잘린 칸은 잘린 범위)로 한 번 더 불러
	 * 산식을 한 곳에 둔다. 직전 칸이 없으면(2칸 미만) SQL을 부르지 않는다.
	 */
	private CoreCounts previousCellCounts(Product product, KstDateRange range, MetricsUnit unit,
			List<TrendPoint> trend) {
		if (trend.size() < 2) {
			return CoreCounts.NONE;
		}
		KstDateRange cell = TrendCells.cellRange(range, unit, trend.get(trend.size() - 2).period());
		return this.query.countCore(product.getId(), cell.startInclusive(), cell.endExclusive());
	}

	/**
	 * 카테고리 비교(ROC-199, 공통 ADR-049 제안). 세부 카테고리(depth 3)가 아니거나 카테고리가 없으면 비교하지 않고 SQL도 부르지 않는다. 비교 상품의 카테고리는
	 * {@code product.categoryId} 기준이고 상위 카테고리 보정(ADR-023)은 하지 않는다. 요청 기업의 상품은 SQL이 뺀다.
	 */
	private CategoryComparison categoryComparison(Product product, Optional<Category> category, KstDateRange range) {
		if (category.isEmpty() || !category.get().isLeaf()) {
			return null;
		}
		CategoryBaselineCounts counts = this.query.countCategoryBaseline(product.getCategoryId(),
				product.getCompanyId(), range.startInclusive(), range.endExclusive());
		return CategoryComparison.of(category.get().getName(), counts);
	}

	/**
	 * 가격 위치와 그 정확한 분수(ROC-138·ROC-199). 테스트 상품에 중량이 없으면(V8 전 승인) 통계를 계산하지 않는다. 낼 수 있는지와 값은
	 * {@link PricePositionCalculator}가 정한다.
	 */
	private PriceReading priceReading(Product product, Optional<Category> category) {
		if (product.getTotalAmount() == null || product.getCategoryId() == null) {
			return null;
		}
		return PricePositionCalculator.calculate(product.getPrice(), product.getTotalAmount(), product.getAmountUnit(),
				category.map(Category::isLeaf).orElse(false), category.map(Category::getAmountUnit).orElse(null),
				() -> this.priceStats.compute(product.getCategoryId(), CategoryPriceStatService.MIN_SAMPLE_COUNT));
	}

	/**
	 * 수집 점검(ROC-138). 고유 구매자가 없으면 SQL을 부르지 않는다. 로그에는 상품 ID·기간·비율·건수만 쓴다(소비자 ID를 쓰지 않는다).
	 */
	private void checkCollection(Product product, KstDateRange range, CoreCounts counts) {
		if (counts.uniqueBuyers() <= 0) {
			return;
		}
		long buyersWithoutView = this.query.countBuyersWithoutView(product.getId(), range.startInclusive(),
				range.endExclusive());
		if (this.collectionCheck.exceeds(buyersWithoutView, counts.uniqueBuyers())) {
			logger.warn("수집 점검: 조회 없는 구매 비율이 기준을 넘었습니다 productId={} from={} to={} ratio={} buyersWithoutView={}",
					product.getId(), range.from(), range.to(),
					this.collectionCheck.ratio(buyersWithoutView, counts.uniqueBuyers()), buyersWithoutView);
		}
	}

	private Segments segments(Product product, KstDateRange range) {
		return SegmentCells
			.fill(this.query.countSegments(product.getId(), range.startInclusive(), range.endExclusive()),
					this.smallSample);
	}

	private static MetricsUnit parseUnit(String unit) {
		if (isBlank(unit)) {
			return MetricsUnit.DAY;
		}
		MetricsUnit parsed = MetricsUnit.fromValue(unit.strip());
		if (parsed == null) {
			throw new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
					Map.of("fields", List.of(field("unit", "unit은 day 또는 week로 입력해 주세요."))));
		}
		return parsed;
	}

	private static Map<String, String> field(String name, String reason) {
		return Map.of("field", name, "reason", reason);
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

}
