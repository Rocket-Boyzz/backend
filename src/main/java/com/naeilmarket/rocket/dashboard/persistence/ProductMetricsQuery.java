package com.naeilmarket.rocket.dashboard.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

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

	private final JdbcTemplate jdbc;

	public ProductMetricsQuery(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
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

	static String coreSql() {
		return CORE_SQL;
	}

	private static OffsetDateTime utc(Instant instant) {
		return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
	}

	/**
	 * 기간 안 {@code product_view} 행 수, {@code virtual_purchase} 행 수(주문 항목 수, {@code quantity} 합이 아님), 각각의 서로 다른
	 * {@code consumerId} 수.
	 */
	public record CoreCounts(long views, long purchases, long uniqueViewers, long uniqueBuyers) {

		/** 계산할 기간이 없을 때(운영 기간과 겹치지 않음). */
		public static final CoreCounts NONE = new CoreCounts(0, 0, 0, 0);

	}

}
