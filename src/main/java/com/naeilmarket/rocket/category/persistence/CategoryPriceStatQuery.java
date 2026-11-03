package com.naeilmarket.rocket.category.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 카테고리 가격 참고 통계 SQL(ai {@code docs/data/category-price-stat.md} 2·3절, ADR 2026-11-03-category-price-stats).
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>표본·분위수·반올림은 문서 3절 계산 SQL 그대로 DB에서 한다. 상품마다의 100g(ml)당 가격은 반올림하지 않고, 네 가격만
 * {@code ::numeric} 뒤 {@code round()}로 원 단위 정수가 된다({@code double precision}의 {@code round()}는 0.5를 짝수 쪽으로
 * 보낸다).</li>
 * <li>계산과 저장은 한 문장({@code insert ... select})이다. {@code computedAt}은 그 문장의 시작 시각
 * ({@code statement_timestamp()})이라 표본을 읽은 스냅숏과 거의 같은 시각이다.</li>
 * <li>행은 추가만 한다. 현재 값은 가장 최근 {@code computedAt}, 같으면 {@code id}가 큰 행이다(V1 인덱스
 * {@code ("categoryId", "computedAt")}).</li>
 * </ul>
 */
@Repository
public class CategoryPriceStatQuery {

	private static final String COLUMNS = """
			status, "sampleCount", "medianPrice", "refLowPrice", "refHighPrice", "methodVersion", "computedAt"
			""";

	private static final String LATEST_SQL = "select " + COLUMNS + """
			from "categoryPriceStat"
			where "categoryId" = ?
			order by "computedAt" desc, id desc
			limit 1
			""";

	/**
	 * 그 시각 뒤에 표본 후보(그 카테고리의 기존 상품)가 추가되거나 바뀌었는지. 상태·가격·중량이 바뀌면 {@code updatedAt}이, 새로 적재되면
	 * {@code createdAt}이 그 시각보다 늦다. 테스트 상품(upcoming)은 표본에 들지 않아 보지 않는다(ai 문서 6절). 판정의 한계(행 삭제,
	 * {@code updatedAt}을 바꾸지 않는 수정, 다른 카테고리로 옮김)는 ADR에 적었다.
	 */
	private static final String CANDIDATE_CHANGED_SQL = """
			select exists (
			    select 1
			    from product
			    where "categoryId" = ?
			      and "productType" = 'existing'
			      and greatest("createdAt", "updatedAt") > ?
			)
			""";

	/** ai 문서 3절 계산 SQL에 표본 수 기준(insufficient이면 네 가격 NULL)과 저장을 더했다. */
	private static final String COMPUTE_SQL = """
			with sample as (
			    select p.id, p.price * 100.0 / p."totalAmount" as "per100Price"
			    from product p
			    join category c on c.id = p."categoryId"
			    where p."categoryId" = :categoryId
			      and p."productType" = 'existing'
			      and p.status = 'listed'
			      and p."totalAmount" is not null
			      and p."amountUnit" = c."amountUnit"
			),
			summary as (
			    select count(*)::integer as "sampleCount",
			           round((percentile_cont(0.5) within group (order by "per100Price"))::numeric)::integer as "medianPrice",
			           round((percentile_cont(0.25) within group (order by "per100Price"))::numeric)::integer as "refLowPrice",
			           round((percentile_cont(0.75) within group (order by "per100Price"))::numeric)::integer as "refHighPrice",
			           round(avg("per100Price"))::integer as "avgPrice",
			           coalesce(array_agg(id order by id), '{}') as "sampleProductIds"
			    from sample
			)
			insert into "categoryPriceStat" ("categoryId", "sampleCount", "medianPrice", "refLowPrice", "refHighPrice",
			    "avgPrice", "sampleProductIds", "methodVersion", status, "computedAt")
			select :categoryId,
			       "sampleCount",
			       case when "sampleCount" >= :minSampleCount then "medianPrice" end,
			       case when "sampleCount" >= :minSampleCount then "refLowPrice" end,
			       case when "sampleCount" >= :minSampleCount then "refHighPrice" end,
			       case when "sampleCount" >= :minSampleCount then "avgPrice" end,
			       "sampleProductIds",
			       :methodVersion,
			       case when "sampleCount" >= :minSampleCount then 'ok' else 'insufficient' end,
			       statement_timestamp()
			from summary
			returning
			""" + COLUMNS;

	private static final RowMapper<CategoryPriceStat> ROW = CategoryPriceStatQuery::mapRow;

	private final JdbcTemplate jdbc;

	private final NamedParameterJdbcTemplate named;

	CategoryPriceStatQuery(JdbcTemplate jdbc, NamedParameterJdbcTemplate named) {
		this.jdbc = jdbc;
		this.named = named;
	}

	/** 그 카테고리의 현재 통계 행. 없으면 비어 있다. */
	public Optional<CategoryPriceStat> findLatest(int categoryId) {
		List<CategoryPriceStat> rows = this.jdbc.query(LATEST_SQL, ROW, categoryId);
		return rows.stream().findFirst();
	}

	/** {@code since} 뒤에 그 카테고리의 기존 상품이 추가되거나 바뀌었는지. */
	public boolean hasCandidateChangedSince(int categoryId, Instant since) {
		return Boolean.TRUE.equals(this.jdbc.queryForObject(CANDIDATE_CHANGED_SQL, Boolean.class, categoryId,
				OffsetDateTime.ofInstant(since, ZoneOffset.UTC)));
	}

	/**
	 * 지금 표본으로 계산해 새 행을 넣고 그 행을 돌려준다. 이전 행은 지우지 않는다.
	 * @param minSampleCount 이 수 이상이면 ok, 미만이면 insufficient(네 가격 NULL)
	 */
	public CategoryPriceStat computeAndInsert(int categoryId, String methodVersion, int minSampleCount) {
		return this.named.queryForObject(COMPUTE_SQL, Map.of("categoryId", categoryId, "methodVersion", methodVersion,
				"minSampleCount", minSampleCount), ROW);
	}

	private static CategoryPriceStat mapRow(ResultSet rs, int rowNum) throws SQLException {
		return new CategoryPriceStat(rs.getString("status"), rs.getInt("sampleCount"),
				rs.getObject("medianPrice", Integer.class), rs.getObject("refLowPrice", Integer.class),
				rs.getObject("refHighPrice", Integer.class), rs.getString("methodVersion"),
				rs.getObject("computedAt", OffsetDateTime.class).toInstant());
	}

}
