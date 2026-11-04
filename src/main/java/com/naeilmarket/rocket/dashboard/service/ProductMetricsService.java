package com.naeilmarket.rocket.dashboard.service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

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
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.PricePosition;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Segments;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.TrendPoint;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.CoreCounts;
import com.naeilmarket.rocket.product.entity.Product;
import com.naeilmarket.rocket.product.persistence.ProductRepository;

/**
 * 상품·기간별 핵심 지표, 일·주 추이, 고객군, 소표본 여부, 서버 판정(API 명세서 §10, FR-032~036, BR-007~010, 지표 정의 초안 ROC-157, ADR
 * 2026-11-02-dashboard-core-metrics·2026-11-02-dashboard-trend·2026-11-02-dashboard-segments·2026-11-02-dashboard-small-sample·
 * 2026-11-03-dashboard-judgements).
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
 * <li>지표 SQL은 최대 6개다(상품·카테고리 조회 제외: core, trend, 주 칸 trend(unit=day이고 데이터가 있을 때), segments, 수집 점검(고유
 * 구매자가 있을 때), 가격 통계 계산(테스트 상품에 중량이 있고 세부 카테고리·같은 단위일 때)). 대시보드 지표 API 3초(NFR-010).</li>
 * </ul>
 */
@Service
public class ProductMetricsService {

	/** 수집 기준 문구(API 명세서 §10 응답 예). 화면이 그대로 보인다. */
	static final String COLLECTION_BASIS = "로그인한 소비자의 상세 조회·가상 구매";

	private static final Pattern DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");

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

	/**
	 * @param trendConversionWindow 추이의 전환 기간(초안 3.4절, 기본 7일). 칸 안 첫 조회 시각 이상, 첫 조회 + 이 기간 미만의 구매를 전환으로
	 * 본다
	 * @param smallSample 소표본 판정(ROC-137). 기준값은 설정 {@code rocket.dashboard.small-sample-viewers}
	 * @param proposed 서버 판정 묶음(ROC-138)
	 * @param collectionCheck 수집 점검 기준(ROC-138)
	 * @param categories 테스트 상품 카테고리(가격 위치, ROC-138). 읽기만 한다
	 * @param priceStats 카테고리 가격 통계 계산(ROC-123). 저장하지 않는 {@code compute}만 부른다
	 */
	public ProductMetricsService(ProductRepository products, ProductMetricsQuery query, Clock clock,
			@Value("${rocket.dashboard.trend-conversion-window}") Duration trendConversionWindow,
			SmallSampleRule smallSample, ProposedMetricsBuilder proposed, CollectionCheckRule collectionCheck,
			CategoryRepository categories, CategoryPriceStatQuery priceStats) {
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
	}

	/**
	 * 자사 상품의 핵심 지표, 추이, 고객군, 서버 판정.
	 * @param from 시작일 {@code YYYY-MM-DD}(KST, 포함). 비어 있으면 운영 기간 시작(진열일)
	 * @param to 종료일 {@code YYYY-MM-DD}(KST, 포함). 비어 있으면 운영 기간 끝(오늘, 내린 상품은 내린 날 = {@code hiddenAt}의 KST 날짜)
	 * @param unit {@code day}(비어 있으면)·{@code week}. 추이 칸의 단위이고 응답 {@code range.unit}에 돌려준다
	 * @throws BusinessException 401 {@code UNAUTHORIZED}, 403 {@code FORBIDDEN}, 404 {@code PRODUCT_NOT_FOUND}, 403
	 * {@code FORBIDDEN_COMPANY}, 400 {@code INVALID_RANGE}, 400 {@code INVALID_INPUT}
	 */
	// core·trend·segments·수집 점검 쿼리가 같은 스냅샷을 보게 해 칸별 views·purchases의 합과 고객군 축별 고유 수의 합이 core와 어긋나지 않게 한다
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
		KstDateRange requested = requestedRange(from, to, operating);
		MetricsUnit metricsUnit = parseUnit(unit);

		Optional<KstDateRange> counted = operating.intersect(requested);
		CoreCounts counts = counted
			.map((range) -> this.query.countCore(product.getId(), range.startInclusive(), range.endExclusive()))
			.orElse(CoreCounts.NONE);
		Optional<KstDateRange> withEvents = counted.filter((range) -> counts.hasEvents());
		List<TrendPoint> trend = withEvents.map((range) -> trend(product, range, metricsUnit)).orElse(List.of());
		List<TrendPoint> weekTrend = (metricsUnit == MetricsUnit.WEEK) ? trend
				: withEvents.map((range) -> trend(product, range, MetricsUnit.WEEK)).orElse(List.of());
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
				this.proposed.build(counts, trend, weekTrend, segments, pricePosition(product)));
	}

	private List<TrendPoint> trend(Product product, KstDateRange range, MetricsUnit unit) {
		return TrendCells.fill(range, unit, this.query.countTrend(product.getId(), range.startInclusive(),
				range.endExclusive(), unit, this.trendConversionWindow), this.smallSample);
	}

	/**
	 * 가격 위치(ROC-138). 테스트 상품에 중량이 없으면(V8 전 승인) 카테고리도 읽지 않는다. 낼 수 있는지와 값은
	 * {@link PricePositionCalculator}가 정한다.
	 */
	private PricePosition pricePosition(Product product) {
		if (product.getTotalAmount() == null || product.getCategoryId() == null) {
			return null;
		}
		Optional<Category> category = this.categories.findById(product.getCategoryId());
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

	/**
	 * 요청 기간. 형식이 틀린 항목을 모두 모아 400 {@code INVALID_RANGE}로 알린다. 생략한 쪽을 운영 기간으로 채운 뒤 시작일이 종료일보다 늦어도
	 * 같은 오류다(예: 오늘 뒤의 from만 보냄, 내린 상품이면 내린 날 뒤의 from만 보냄).
	 */
	private static KstDateRange requestedRange(String from, String to, KstDateRange operating) {
		List<Map<String, String>> invalid = new ArrayList<>();
		LocalDate fromDate = null;
		LocalDate toDate = null;
		if (!isBlank(from)) {
			fromDate = parseDate(from);
			if (fromDate == null) {
				invalid.add(field("from", "from은 YYYY-MM-DD 형식의 날짜로 입력해 주세요."));
			}
		}
		if (!isBlank(to)) {
			toDate = parseDate(to);
			if (toDate == null) {
				invalid.add(field("to", "to는 YYYY-MM-DD 형식의 날짜로 입력해 주세요."));
			}
		}
		if (!invalid.isEmpty()) {
			throw invalidRange(invalid);
		}
		LocalDate start = (fromDate != null) ? fromDate : operating.from();
		LocalDate end = (toDate != null) ? toDate : operating.to();
		if (start.isAfter(end)) {
			// 보낸 쪽을 알려 준다. 둘 다 보냈으면 from.
			String name = (fromDate != null) ? "from" : "to";
			throw invalidRange(List.of(field(name,
					"시작일이 종료일보다 늦습니다. 생략한 쪽은 운영 기간의 시작일(진열일)·종료일(오늘, 내린 상품은 내린 날)로 채웁니다.")));
		}
		return new KstDateRange(start, end);
	}

	/**
	 * 앞뒤 공백을 지운 뒤 정확히 {@code YYYY-MM-DD}(ASCII 숫자)이고 실제 있는 날짜면 그 날짜, 아니면 {@code null}. {@code +2026-11-01}처럼
	 * 부호가 있거나 시각이 붙은 값은 받지 않는다.
	 */
	private static LocalDate parseDate(String value) {
		String stripped = value.strip();
		if (!DATE.matcher(stripped).matches()) {
			return null;
		}
		try {
			// ISO_LOCAL_DATE는 STRICT라 2026-02-30 같은 없는 날짜를 거부한다.
			return LocalDate.parse(stripped);
		}
		catch (DateTimeParseException ex) {
			return null;
		}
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

	private static BusinessException invalidRange(List<Map<String, String>> fields) {
		return new BusinessException(ErrorCode.INVALID_RANGE, ErrorCode.INVALID_RANGE.message(),
				Map.of("fields", fields));
	}

	private static Map<String, String> field(String name, String reason) {
		return Map.of("field", name, "reason", reason);
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

}
