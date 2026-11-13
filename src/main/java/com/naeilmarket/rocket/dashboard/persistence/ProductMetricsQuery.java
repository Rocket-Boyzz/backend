package com.naeilmarket.rocket.dashboard.persistence;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import com.naeilmarket.rocket.consumer.entity.AgeGroup;
import com.naeilmarket.rocket.consumer.entity.Gender;
import com.naeilmarket.rocket.dashboard.service.MetricsUnit;

/**
 * 대시보드 지표 집계 SQL(지표 정의 초안 ROC-157 1·2절). 원천은 {@code behaviorEvent}뿐이고 지표는 {@code product_view}·
 * {@code virtual_purchase}만 센다({@code cart_add}는 쓰지 않는다, BR-008). {@code impression}은 노출 대비 조회율의 고유 노출자
 * ({@link CoreCounts#uniqueImpressed()})와 노출·조회가 모두 있는 소비자({@link CoreCounts#impressedViewers()}, ROC-138·ROC-157
 * 2.4절)에만 센다.
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>DB에서 {@code count}·{@code count(distinct)} 한 번으로 센다. 행을 앱으로 읽어 오지 않는다(대시보드 3초, NFR-010).</li>
 * <li>조건은 V1 인덱스 {@code behaviorEvent ("productId", "eventType", "occurredAt")}를 그대로 탄다: 상품 같음, 이벤트 종류 목록,
 * 발생 시각 범위. 조건 컬럼에 함수·형 변환을 씌우지 않는다.</li>
 * <li>{@code consumer} 표와 조인하지 않는다. 탈퇴한 소비자의 이벤트도 센다(이벤트 보존).</li>
 * <li>추이(ROC-135)·고객군(ROC-136)은 이 클래스에 쿼리를 더한다. 같은 조건(상품·기간)을 쓴다.</li>
 * </ul>
 * 추이({@link #countTrend})는 지표 정의 초안 3.4절을 따른다. 칸 나누기(Asia/Seoul 날짜·월요일 시작 주)와 칸별 첫 조회 시각도 SQL에서 구한다.
 * 고객군({@link #countSegments})은 core와 같은 산식을 이벤트 행의 {@code ageGroup}·{@code gender}(기록 시점 값)별로 센다.
 * 수집 점검({@link #countBuyersWithoutView}, ROC-138)은 기간 안 조회 없이 구매한 고유 소비자를 센다.
 * 카테고리 비교({@link #countCategoryBaseline}, ROC-199)는 같은 세부 카테고리 비교 상품의 상품별 고유 수를 합한다. 이 SQL만 상품 하나가 아니라 카테고리의 이벤트를
 * 읽으므로 {@code behaviorEvent ("categoryId", "eventType", "occurredAt")} 인덱스를 탄다.
 * 가격 평가 분포({@link #countPriceRatings}, ROC-317)만 {@code behaviorEvent}가 아니라 {@code priceRating}을 읽는다(평가는 행동 이벤트가 아니다, ADR
 * 2026-11-12-price-rating).
 */
@Repository
public class ProductMetricsQuery {

	/**
	 * 핵심 지표와 노출 대비 조회율의 값(ROC-138, 지표 정의 ROC-157 2.4절)을 한 번에 센다. 안쪽에서 소비자({@code consumerId})별로 한 번
	 * 묶어 종류별 행 수를 세고, 바깥에서 그 합(조회·구매 행 수)과 소비자 수를 센다. 노출과 조회가 모두 있는 소비자 수({@code impressedViewers})는
	 * 이렇게 묶어야 한 번에 센다. 노출·조회의 순서는 보지 않는다. 조건 모양(상품 같음·이벤트 종류 목록·발생 시각 범위)은 안쪽 쿼리에 그대로 있어
	 * V1 인덱스를 탄다. 데이터 없음 판단({@link CoreCounts#hasEvents()})은 조회·구매만 본다. 행이 없어도 합은 0이다.
	 */
	private static final String CORE_SQL = """
			select coalesce(sum(c.views), 0)::bigint as views,
			       coalesce(sum(c.purchases), 0)::bigint as purchases,
			       count(*) filter (where c.views > 0) as "uniqueViewers",
			       count(*) filter (where c.purchases > 0) as "uniqueBuyers",
			       count(*) filter (where c.impressions > 0) as "uniqueImpressed",
			       count(*) filter (where c.impressions > 0 and c.views > 0) as "impressedViewers"
			from (
			    select "consumerId",
			           count(*) filter (where "eventType" = 'product_view') as views,
			           count(*) filter (where "eventType" = 'virtual_purchase') as purchases,
			           count(*) filter (where "eventType" = 'impression') as impressions
			    from "behaviorEvent"
			    where "productId" = ?
			      and "eventType" in ('product_view', 'virtual_purchase', 'impression')
			      and "occurredAt" >= ?
			      and "occurredAt" < ?
			    group by "consumerId"
			) c
			""";

	/**
	 * 수집 점검(ROC-138, 공통 ADR-029 제안): 기간 안 {@code virtual_purchase}가 있는 소비자 중 같은 기간 안 {@code product_view}가 없는 소비자
	 * 수. 구매와 조회 모두 상품 같음·이벤트 종류 하나·발생 시각 범위라 V1 인덱스를 탄다. 결과는 로그에만 쓴다(응답에 넣지 않는다).
	 */
	private static final String BUYERS_WITHOUT_VIEW_SQL = """
			select count(distinct p."consumerId")
			from "behaviorEvent" p
			where p."productId" = :productId
			  and p."eventType" = 'virtual_purchase'
			  and p."occurredAt" >= :from
			  and p."occurredAt" < :to
			  and not exists (
			      select 1
			      from "behaviorEvent" v
			      where v."productId" = :productId
			        and v."eventType" = 'product_view'
			        and v."occurredAt" >= :from
			        and v."occurredAt" < :to
			        and v."consumerId" = p."consumerId"
			  )
			""";

	/**
	 * 추이 칸별 값(초안 3.4절). 칸 = {@code date_trunc(:unit, occurredAt의 Asia/Seoul 시각)}의 날짜. PostgreSQL {@code week}는 ISO 주라
	 * 월요일 00:00 KST에 시작한다.
	 * <ul>
	 * <li>{@code viewerCells}: 칸·조회자마다 조회 수와 그 칸 안 첫 조회 시각.</li>
	 * <li>{@code purchases}: 전환을 찾을 구매. 첫 조회는 R 끝 전이고 전환 기간은 첫 조회부터라, 찾는 범위는 R 시작 ~ R 끝 + 전환 기간이다.</li>
	 * <li>{@code convertedCells}: 칸의 조회자 중 첫 조회 시각 이상, 첫 조회 + 전환 기간 <b>미만</b>에 구매가 있는 소비자 수. 구매가 칸·R 밖이어도
	 * 된다. 첫 조회 전 구매는 세지 않는다.</li>
	 * <li>{@code purchaseCells}: R 안 구매 행 수를 구매한 칸에 넣는다.</li>
	 * </ul>
	 * 두 번 읽는 {@code behaviorEvent}는 모두 상품 같음·이벤트 종류 하나·발생 시각 범위라 V1 인덱스를 탄다. 조회와 구매가 없는 칸은 행이
	 * 없다(서비스가 0으로 채운다).
	 */
	private static final String TREND_SQL = """
			with "viewerCells" as (
			    select date_trunc(:unit, "occurredAt" at time zone 'Asia/Seoul')::date as period,
			           "consumerId",
			           count(*) as views,
			           min("occurredAt") as "firstViewAt"
			    from "behaviorEvent"
			    where "productId" = :productId
			      and "eventType" = 'product_view'
			      and "occurredAt" >= :from
			      and "occurredAt" < :to
			    group by 1, "consumerId"
			),
			purchases as (
			    select "consumerId", "occurredAt"
			    from "behaviorEvent"
			    where "productId" = :productId
			      and "eventType" = 'virtual_purchase'
			      and "occurredAt" >= :from
			      and "occurredAt" < :purchaseSearchTo
			),
			"viewCells" as (
			    select period, sum(views) as views, count(*) as "uniqueViewers"
			    from "viewerCells"
			    group by period
			),
			"convertedCells" as (
			    select v.period, count(distinct v."consumerId") as "convertedViewers"
			    from "viewerCells" v
			    join purchases p on p."consumerId" = v."consumerId"
			     and p."occurredAt" >= v."firstViewAt"
			     and p."occurredAt" < v."firstViewAt" + cast(:conversionWindow as interval)
			    group by v.period
			),
			"purchaseCells" as (
			    select date_trunc(:unit, "occurredAt" at time zone 'Asia/Seoul')::date as period, count(*) as purchases
			    from purchases
			    where "occurredAt" < :to
			    group by 1
			)
			select coalesce(v.period, pc.period) as period,
			       coalesce(v.views, 0) as views,
			       coalesce(pc.purchases, 0) as purchases,
			       coalesce(v."uniqueViewers", 0) as "uniqueViewers",
			       coalesce(c."convertedViewers", 0) as "convertedViewers"
			from "viewCells" v
			full join "purchaseCells" pc on pc.period = v.period
			left join "convertedCells" c on c.period = v.period
			order by 1
			""";

	/**
	 * 고객군 값(초안 2·4절). core와 같은 조건·산식을 이벤트 행의 {@code ageGroup}·{@code gender}로 묶어 세 축(연령대×성별, 연령대, 성별)을
	 * {@code grouping sets} 한 번에 센다. 표를 한 번만 읽고, 조건은 core와 같아 V1 인덱스를 탄다.
	 * <ul>
	 * <li>{@code groupingId} = {@code grouping("ageGroup", gender)}: 묶지 않은 컬럼의 비트가 1이다. 0 = 연령대×성별, 1 = 연령대만, 2 =
	 * 성별만. 두 컬럼은 NOT NULL이라 NULL로도 구분할 수 있지만, 뜻을 분명히 하려고 이 값으로 축을 고른다.</li>
	 * <li>프로필이 바뀐 소비자는 행마다 값이 달라 두 고객군에 모두 셀 수 있다(초안 4절).</li>
	 * <li>이벤트가 없는 고객군은 행이 없다(서비스가 0으로 채운다).</li>
	 * </ul>
	 */
	private static final String SEGMENTS_SQL = """
			select "ageGroup",
			       gender,
			       grouping("ageGroup", gender) as "groupingId",
			       count(distinct "consumerId") filter (where "eventType" = 'product_view') as "uniqueViewers",
			       count(distinct "consumerId") filter (where "eventType" = 'virtual_purchase') as "uniqueBuyers"
			from "behaviorEvent"
			where "productId" = ?
			  and "eventType" in ('product_view', 'virtual_purchase')
			  and "occurredAt" >= ?
			  and "occurredAt" < ?
			group by grouping sets (("ageGroup", gender), ("ageGroup"), (gender))
			""";

	/**
	 * 카테고리 비교(ROC-199, 공통 ADR-049 제안): 같은 세부 카테고리에서 계산 시점 {@code status = 'listed'}인 비교 상품의 상품별 고유 조회자·고유 구매자를 센 뒤
	 * 유형별로 합한다. 상품 안에서 고유 소비자를 세므로 같은 소비자가 두 상품을 봤으면 두 번 센다(상품별 평균을 합산).
	 * <ul>
	 * <li>{@code candidates}: 같은 {@code product."categoryId"}의 진열 중 상품. 기존 상품({@code existing}) 또는 요청 기업이 아닌 기업의 테스트 상품({@code upcoming}).
	 * 요청 기업의 상품(보고 있는 상품 포함)은 빠진다. 내린 상품(hidden)은 이벤트가 남아 있어도 빠진다.</li>
	 * <li>{@code perProduct}: 후보 상품의 이벤트만 센다. 이벤트는 카테고리·종류·발생 시각 인덱스({@code behaviorEvent ("categoryId", "eventType",
	 * "occurredAt")})로 한 번 읽고 후보와 상품 ID로 잇는다. 조건 컬럼에 함수·형 변환을 씌우지 않는다. 이벤트의 {@code categoryId}는 기록 시점의 상품
	 * 카테고리라 상품의 {@code categoryId}와 같다.</li>
	 * <li>{@code testCompanies}: 기간 안 고유 조회자가 1명 이상인 테스트 상품의 서로 다른 기업 수. 조회자 없이 구매만 있는 기업은 이 수에 세지 않는다(조회자 합에 기여하지 않아 평균이 한 기업의 값이 되는 것을 막으려는 기준이다).
	 * 다만 그 기업 상품의 고유 구매자는 {@code testBuyers} 합에 그대로 들어간다(core의 {@code uniqueBuyers}와 같은 방침: 조회 없는 구매도 센다). 그래서 테스트 상품 평균 전환율이 1을 넘을 수 있다. 기업 ID는
	 * 합계로만 쓰고 돌려주지 않는다.</li>
	 * <li>행이 없으면 모든 값이 0이다.</li>
	 * </ul>
	 */
	private static final String CATEGORY_BASELINE_SQL = """
			with candidates as (
			    select id, "productType", "companyId"
			    from product
			    where "categoryId" = :categoryId
			      and status = 'listed'
			      and ("productType" = 'existing'
			           or ("productType" = 'upcoming' and "companyId" <> :companyId))
			),
			"perProduct" as (
			    select c."productType",
			           c."companyId",
			           count(distinct e."consumerId") filter (where e."eventType" = 'product_view') as viewers,
			           count(distinct e."consumerId") filter (where e."eventType" = 'virtual_purchase') as buyers
			    from "behaviorEvent" e
			    join candidates c on c.id = e."productId"
			    where e."categoryId" = :categoryId
			      and e."eventType" in ('product_view', 'virtual_purchase')
			      and e."occurredAt" >= :from
			      and e."occurredAt" < :to
			    group by e."productId", c."productType", c."companyId"
			)
			select coalesce(sum(viewers) filter (where "productType" = 'existing'), 0)::bigint as "existingViewers",
			       coalesce(sum(buyers) filter (where "productType" = 'existing'), 0)::bigint as "existingBuyers",
			       coalesce(sum(viewers) filter (where "productType" = 'upcoming'), 0)::bigint as "testViewers",
			       coalesce(sum(buyers) filter (where "productType" = 'upcoming'), 0)::bigint as "testBuyers",
			       count(distinct "companyId") filter (where "productType" = 'upcoming' and viewers > 0) as "testCompanies"
			from "perProduct"
			""";

	/**
	 * 가격 평가 분포(FR-039, ROC-317, ADR 2026-11-12-price-survey): 이 상품의 평가({@code priceRating})를 답별로 센다. 평가 행 수(주문 품목 단위)이고 고유
	 * 소비자로 줄이지 않는다. 기간 기준은 평가 제출 시각({@code priceRating."createdAt"})이 아니라 <b>주문 시각</b>({@code virtualOrder."createdAt"})이다.
	 * <ul>
	 * <li>경로: 주문 품목의 상품 인덱스({@code virtualOrderItem_productId_idx})로 이 상품의 품목을 찾고, 평가는 기본 키 {@code ("virtualOrderId",
	 * "productId")}로, 주문은 인덱스로 잇는 계획이 있다(순차 탐색을 끈 상태에서 확인). 다만 기본 설정의 계획은 평가 표를 한 번 읽는다(Seq Scan, 상품 ID 필터).
	 * 평가 표만으로는 상품 ID로 찾을 인덱스가 없다(기본 키가 주문 ID로 시작한다). 합성 데이터(주문 30만·품목 11.7만·평가 약 3.5만, 상품 300개)에서 약 10ms였다. 평가가 수십만
	 * 건 규모가 되면 {@code priceRating ("productId", "virtualOrderId")} 인덱스(V18)를 다시 판단한다. 조건 컬럼에 함수·형 변환을 씌우지 않는다.</li>
	 * <li>{@code count(*) filter}로 세 답을 한 번에 센다. 평가가 없으면 행은 하나이고 모두 0이다.</li>
	 * <li>{@code consumer} 표와 조인하지 않는다(탈퇴한 소비자의 평가도 센다). 소비자·주문 ID는 돌려주지 않는다.</li>
	 * </ul>
	 */
	private static final String PRICE_RATINGS_SQL = """
			select count(*) filter (where r.rating = 'expensive') as expensive,
			       count(*) filter (where r.rating = 'fair') as fair,
			       count(*) filter (where r.rating = 'cheap') as cheap
			from "virtualOrderItem" i
			join "priceRating" r on r."virtualOrderId" = i."virtualOrderId" and r."productId" = i."productId"
			join "virtualOrder" o on o.id = i."virtualOrderId"
			where i."productId" = ?
			  and o."createdAt" >= ?
			  and o."createdAt" < ?
			""";

	/** {@code grouping("ageGroup", gender)} 값. */
	private static final int GROUPED_BY_BOTH = 0;

	private static final int GROUPED_BY_AGE_GROUP = 1;

	private static final int GROUPED_BY_GENDER = 2;

	private final JdbcTemplate jdbc;

	private final NamedParameterJdbcTemplate namedJdbc;

	public ProductMetricsQuery(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
		this.namedJdbc = new NamedParameterJdbcTemplate(jdbc);
	}

	/**
	 * 상품 하나의 핵심 지표 원값.
	 * @param fromInclusive 이 시각 이상
	 * @param toExclusive 이 시각 미만
	 */
	public CoreCounts countCore(UUID productId, Instant fromInclusive, Instant toExclusive) {
		CoreCounts counts = this.jdbc.queryForObject(CORE_SQL,
				(rs, rowNum) -> new CoreCounts(rs.getLong("views"), rs.getLong("purchases"),
						rs.getLong("uniqueViewers"), rs.getLong("uniqueBuyers"), rs.getLong("uniqueImpressed"),
						rs.getLong("impressedViewers")),
				productId, utc(fromInclusive), utc(toExclusive));
		return Objects.requireNonNull(counts);
	}

	/**
	 * 기간 안 구매했지만 같은 기간 안 조회가 없는 고유 소비자 수(수집 점검, ROC-138). 소비자 ID는 돌려주지 않는다.
	 * @param fromInclusive 이 시각 이상
	 * @param toExclusive 이 시각 미만
	 */
	public long countBuyersWithoutView(UUID productId, Instant fromInclusive, Instant toExclusive) {
		Long count = this.namedJdbc.queryForObject(BUYERS_WITHOUT_VIEW_SQL,
				buyersWithoutViewParameters(productId, fromInclusive, toExclusive), Long.class);
		return (count != null) ? count : 0;
	}

	/**
	 * 상품 하나의 추이 칸별 원값(초안 3.4절). 조회도 구매도 없는 칸은 돌려주지 않는다. {@code period} 오름차순.
	 * @param fromInclusive 조회 범위 R 시작(KST 날짜 00:00). 이 시각 이상
	 * @param toExclusive R 끝 다음 날 00:00 KST. 이 시각 미만
	 * @param unit 칸 단위. {@link MetricsUnit#value()}({@code day}·{@code week})가 {@code date_trunc} 단위 이름과 같아 그대로 넘긴다
	 * @param conversionWindow 전환 기간. 첫 조회 시각 이상, 첫 조회 + 이 기간 미만의 구매를 전환으로 본다
	 */
	public List<TrendCounts> countTrend(UUID productId, Instant fromInclusive, Instant toExclusive, MetricsUnit unit,
			Duration conversionWindow) {
		return this.namedJdbc.query(TREND_SQL,
				trendParameters(productId, fromInclusive, toExclusive, unit, conversionWindow),
				(rs, rowNum) -> new TrendCounts(rs.getObject("period", LocalDate.class), rs.getLong("views"),
						rs.getLong("purchases"), rs.getLong("uniqueViewers"), rs.getLong("convertedViewers")));
	}

	/**
	 * 상품 하나의 고객군 원값(초안 2·4절). 이벤트가 있는 고객군만 돌려준다. 순서는 정하지 않는다(서비스가 enum 순서로 놓는다).
	 * @param fromInclusive 이 시각 이상
	 * @param toExclusive 이 시각 미만
	 * @throws IllegalStateException DB에 enum에 없는 연령대·성별 값이 있거나 축을 알 수 없는 행이면(CHECK 제약과 enum이 어긋났다는 뜻이라
	 * 숨기지 않는다)
	 */
	public List<SegmentCounts> countSegments(UUID productId, Instant fromInclusive, Instant toExclusive) {
		return this.jdbc.query(SEGMENTS_SQL, (rs, rowNum) -> {
			int groupingId = rs.getInt("groupingId");
			AgeGroup ageGroup = switch (groupingId) {
				case GROUPED_BY_BOTH, GROUPED_BY_AGE_GROUP -> ageGroup(rs.getString("ageGroup"));
				case GROUPED_BY_GENDER -> null;
				default -> throw new IllegalStateException("알 수 없는 고객군 묶음: " + groupingId);
			};
			Gender gender = (groupingId == GROUPED_BY_AGE_GROUP) ? null : gender(rs.getString("gender"));
			return new SegmentCounts(ageGroup, gender, rs.getLong("uniqueViewers"), rs.getLong("uniqueBuyers"));
		}, productId, utc(fromInclusive), utc(toExclusive));
	}

	/**
	 * 같은 세부 카테고리 비교 상품의 상품별 고유 수 합(ROC-199). 비교 상품의 정의는 {@link #CATEGORY_BASELINE_SQL}에 있다. 개인 단위 값과 상품·기업별 값은 돌려주지
	 * 않는다.
	 * @param categoryId 보고 있는 상품의 세부 카테고리({@code product.categoryId})
	 * @param companyId 요청 기업. 이 기업의 테스트 상품은 비교에서 뺀다
	 * @param fromInclusive 이 시각 이상
	 * @param toExclusive 이 시각 미만
	 */
	public CategoryBaselineCounts countCategoryBaseline(int categoryId, UUID companyId, Instant fromInclusive,
			Instant toExclusive) {
		CategoryBaselineCounts counts = this.namedJdbc.queryForObject(CATEGORY_BASELINE_SQL,
				categoryBaselineParameters(categoryId, companyId, fromInclusive, toExclusive),
				(rs, rowNum) -> new CategoryBaselineCounts(rs.getLong("existingViewers"), rs.getLong("existingBuyers"),
						rs.getLong("testViewers"), rs.getLong("testBuyers"), rs.getLong("testCompanies")));
		return Objects.requireNonNull(counts);
	}

	/**
	 * 상품 하나의 가격 평가 답별 수(ROC-317). 주문 시각이 기간 안인 주문 품목의 평가만 센다. 평가가 없으면 모두 0이다.
	 * @param fromInclusive 주문 시각이 이 시각 이상
	 * @param toExclusive 주문 시각이 이 시각 미만
	 */
	public PriceRatingCounts countPriceRatings(UUID productId, Instant fromInclusive, Instant toExclusive) {
		PriceRatingCounts counts = this.jdbc.queryForObject(PRICE_RATINGS_SQL,
				(rs, rowNum) -> new PriceRatingCounts(rs.getLong("expensive"), rs.getLong("fair"), rs.getLong("cheap")),
				productId, utc(fromInclusive), utc(toExclusive));
		return Objects.requireNonNull(counts);
	}

	static String priceRatingsSql() {
		return PRICE_RATINGS_SQL;
	}

	static String coreSql() {
		return CORE_SQL;
	}

	static String segmentsSql() {
		return SEGMENTS_SQL;
	}

	static String trendSql() {
		return TREND_SQL;
	}

	static String categoryBaselineSql() {
		return CATEGORY_BASELINE_SQL;
	}

	static Map<String, Object> categoryBaselineParameters(int categoryId, UUID companyId, Instant fromInclusive,
			Instant toExclusive) {
		return Map.of("categoryId", categoryId, "companyId", companyId, "from", utc(fromInclusive), "to",
				utc(toExclusive));
	}

	static String buyersWithoutViewSql() {
		return BUYERS_WITHOUT_VIEW_SQL;
	}

	static Map<String, Object> buyersWithoutViewParameters(UUID productId, Instant fromInclusive,
			Instant toExclusive) {
		return Map.of("productId", productId, "from", utc(fromInclusive), "to", utc(toExclusive));
	}

	/** {@link #trendSql()}의 이름 있는 매개변수. 전환 기간은 ISO 8601 기간 문자열(PT168H)로 넘겨 {@code interval}로 바꾼다. */
	static Map<String, Object> trendParameters(UUID productId, Instant fromInclusive, Instant toExclusive,
			MetricsUnit unit, Duration conversionWindow) {
		return Map.of("productId", productId, "unit", unit.value(), "from", utc(fromInclusive), "to", utc(toExclusive),
				"purchaseSearchTo", utc(toExclusive.plus(conversionWindow)), "conversionWindow",
				conversionWindow.toString());
	}

	private static OffsetDateTime utc(Instant instant) {
		return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
	}

	private static AgeGroup ageGroup(String label) {
		return AgeGroup.fromLabel(label)
			.orElseThrow(() -> new IllegalStateException("behaviorEvent에 알 수 없는 ageGroup: " + label));
	}

	private static Gender gender(String label) {
		return Gender.fromLabel(label)
			.orElseThrow(() -> new IllegalStateException("behaviorEvent에 알 수 없는 gender: " + label));
	}

	/**
	 * 기간 안 {@code product_view} 행 수, {@code virtual_purchase} 행 수(주문 항목 수, {@code quantity} 합이 아님), 각각의 서로 다른
	 * {@code consumerId} 수.
	 * @param uniqueImpressed 기간 안 그 상품의 {@code impression}이 있는 서로 다른 {@code consumerId} 수(고유 노출자, ROC-138). 데이터
	 * 없음 판단에는 쓰지 않는다
	 * @param impressedViewers 기간 안 그 상품의 {@code impression}과 {@code product_view}가 모두 있는 서로 다른 {@code consumerId} 수
	 * (순서는 보지 않는다). 노출 대비 조회율의 분자이고 {@code uniqueImpressed} 이하다
	 */
	public record CoreCounts(long views, long purchases, long uniqueViewers, long uniqueBuyers, long uniqueImpressed,
			long impressedViewers) {

		/** 계산할 기간이 없을 때(운영 기간과 겹치지 않음). */
		public static final CoreCounts NONE = new CoreCounts(0, 0, 0, 0, 0, 0);

		/** 기간 안에 조회나 구매가 한 건이라도 있는가. 둘 다 0건이면 "데이터 없음"이다(초안 5.3절). 노출만 있어도 데이터 없음이다. */
		public boolean hasEvents() {
			return this.views > 0 || this.purchases > 0;
		}

	}

	/**
	 * 카테고리 비교 상품의 상품별 고유 수 합(ROC-199). 기업·상품별 값은 없다.
	 * @param existingViewers 기존 상품의 상품별 고유 조회자({@code product_view}) 합
	 * @param existingBuyers 기존 상품의 상품별 고유 구매자({@code virtual_purchase}) 합
	 * @param testViewers 요청 기업이 아닌 기업 테스트 상품의 상품별 고유 조회자 합
	 * @param testBuyers 같은 테스트 상품의 상품별 고유 구매자 합
	 * @param testCompanies 기간 안 고유 조회자가 1명 이상인 테스트 상품의 서로 다른 기업 수. 2곳 미만이면 테스트 상품 평균을 내지 않는다
	 */
	public record CategoryBaselineCounts(long existingViewers, long existingBuyers, long testViewers, long testBuyers,
			long testCompanies) {

		/** 비교 상품에 이벤트가 없을 때. */
		public static final CategoryBaselineCounts NONE = new CategoryBaselineCounts(0, 0, 0, 0, 0);

	}

	/**
	 * 가격 평가 분포의 답별 수(ROC-317). 기간 기준은 주문 시각이다. 소비자·주문 ID 같은 개인 단위 값은 없다.
	 * @param expensive {@code rating = 'expensive'} 평가 수
	 * @param fair {@code rating = 'fair'} 평가 수
	 * @param cheap {@code rating = 'cheap'} 평가 수
	 */
	public record PriceRatingCounts(long expensive, long fair, long cheap) {

		/** 계산할 기간이 없을 때(운영 기간과 겹치지 않음). */
		public static final PriceRatingCounts NONE = new PriceRatingCounts(0, 0, 0);

		/** 세 수의 합. */
		public long responses() {
			return this.expensive + this.fair + this.cheap;
		}

	}

	/**
	 * 추이 한 칸의 원값.
	 * @param period 칸 시작 날짜(KST). 일 단위는 그 날짜, 주 단위는 월요일
	 * @param views 칸 안 {@code product_view} 행 수
	 * @param purchases 칸 안 {@code virtual_purchase} 행 수(구매한 날짜 기준)
	 * @param uniqueViewers 칸 안에 조회한 소비자 수
	 * @param convertedViewers 전환한 조회자 수: 칸의 조회자 중 칸 안 첫 조회부터 전환 기간 안에 구매한 소비자 수. 핵심 지표의
	 * {@code uniqueBuyers}(기간 안 구매자)와 뜻이 다르다
	 */
	public record TrendCounts(LocalDate period, long views, long purchases, long uniqueViewers,
			long convertedViewers) {
	}

	/**
	 * 고객군 한 칸의 원값. 축은 {@code null}이 아닌 쪽으로 정한다: 둘 다 있으면 연령대×성별, 연령대만 있으면 연령대, 성별만 있으면 성별.
	 * @param uniqueViewers 기간 안 그 고객군 값으로 기록된 {@code product_view}의 서로 다른 {@code consumerId} 수
	 * @param uniqueBuyers 기간 안 그 고객군 값으로 기록된 {@code virtual_purchase}의 서로 다른 {@code consumerId} 수
	 */
	public record SegmentCounts(AgeGroup ageGroup, Gender gender, long uniqueViewers, long uniqueBuyers) {
	}

}
