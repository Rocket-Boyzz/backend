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
 * 대시보드 지표 집계 SQL(지표 정의 초안 ROC-157 1·2절). 원천은 {@code behaviorEvent}뿐이고 {@code product_view}·
 * {@code virtual_purchase}만 센다({@code impression}·{@code cart_add}는 쓰지 않는다, BR-008).
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>DB에서 {@code count}·{@code count(distinct)} 한 번으로 센다. 행을 앱으로 읽어 오지 않는다(대시보드 3초, NFR-010).</li>
 * <li>조건은 V1 인덱스 {@code behaviorEvent ("productId", "eventType", "occurredAt")}를 그대로 탄다: 상품 같음, 이벤트 종류 두 개,
 * 발생 시각 범위. 조건 컬럼에 함수·형 변환을 씌우지 않는다.</li>
 * <li>{@code consumer} 표와 조인하지 않는다. 탈퇴한 소비자의 이벤트도 센다(이벤트 보존).</li>
 * <li>추이(ROC-135)·고객군(ROC-136)은 이 클래스에 쿼리를 더한다. 같은 조건(상품·기간)을 쓴다.</li>
 * </ul>
 * 추이({@link #countTrend})는 지표 정의 초안 3.4절을 따른다. 칸 나누기(Asia/Seoul 날짜·월요일 시작 주)와 칸별 첫 조회 시각도 SQL에서 구한다.
 * 고객군({@link #countSegments})은 core와 같은 산식을 이벤트 행의 {@code ageGroup}·{@code gender}(기록 시점 값)별로 센다.
 */
@Repository
public class ProductMetricsQuery {

	private static final String CORE_SQL = """
			select count(*) filter (where "eventType" = 'product_view') as views,
			       count(*) filter (where "eventType" = 'virtual_purchase') as purchases,
			       count(distinct "consumerId") filter (where "eventType" = 'product_view') as "uniqueViewers",
			       count(distinct "consumerId") filter (where "eventType" = 'virtual_purchase') as "uniqueBuyers"
			from "behaviorEvent"
			where "productId" = ?
			  and "eventType" in ('product_view', 'virtual_purchase')
			  and "occurredAt" >= ?
			  and "occurredAt" < ?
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
						rs.getLong("uniqueViewers"), rs.getLong("uniqueBuyers")),
				productId, utc(fromInclusive), utc(toExclusive));
		return Objects.requireNonNull(counts);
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

	static String coreSql() {
		return CORE_SQL;
	}

	static String segmentsSql() {
		return SEGMENTS_SQL;
	}

	static String trendSql() {
		return TREND_SQL;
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
	 */
	public record CoreCounts(long views, long purchases, long uniqueViewers, long uniqueBuyers) {

		/** 계산할 기간이 없을 때(운영 기간과 겹치지 않음). */
		public static final CoreCounts NONE = new CoreCounts(0, 0, 0, 0);

		/** 기간 안에 조회나 구매가 한 건이라도 있는가. 둘 다 0건이면 "데이터 없음"이다(초안 5.3절). */
		public boolean hasEvents() {
			return this.views > 0 || this.purchases > 0;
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
