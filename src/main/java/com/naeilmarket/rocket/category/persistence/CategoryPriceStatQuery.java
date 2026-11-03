package com.naeilmarket.rocket.category.persistence;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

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
 * <li>계산({@link #compute})은 읽기만 한다. 저장된 행과 다를 때만 서비스가 {@link #insert}로 새 행을 넣는다.</li>
 * <li>행은 추가만 한다. 현재 값은 가장 최근 {@code computedAt}, 같으면 {@code id}가 큰 행이다(V1 인덱스
 * {@code ("categoryId", "computedAt")}).</li>
 * </ul>
 */
@Repository
public class CategoryPriceStatQuery {

	private static final String VALUE_COLUMNS = """
			status, "sampleCount", "medianPrice", "refLowPrice", "refHighPrice", "avgPrice", "sampleProductIds"
			""";

	private static final String ROW_COLUMNS = VALUE_COLUMNS.strip() + """
			, "methodVersion", "computedAt"
			""";

	/** ai 문서 3절 계산 SQL에 표본 수 기준(insufficient이면 네 가격 NULL)을 더했다. */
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
			select case when "sampleCount" >= :minSampleCount then 'ok' else 'insufficient' end as status,
			       "sampleCount",
			       case when "sampleCount" >= :minSampleCount then "medianPrice" end as "medianPrice",
			       case when "sampleCount" >= :minSampleCount then "refLowPrice" end as "refLowPrice",
			       case when "sampleCount" >= :minSampleCount then "refHighPrice" end as "refHighPrice",
			       case when "sampleCount" >= :minSampleCount then "avgPrice" end as "avgPrice",
			       "sampleProductIds"
			from summary
			""";

	private static final String LATEST_SQL = "select " + ROW_COLUMNS + """
			from "categoryPriceStat"
			where "categoryId" = ?
			order by "computedAt" desc, id desc
			limit 1
			""";

	/**
	 * {@code computedAt}은 DB 시계({@code clock_timestamp()})다. 트랜잭션 시작 시각({@code now()})이 아니라 넣는 순간이라, 뒤에 넣은 행이
	 * 가장 최근 행이 된다.
	 */
	private static final String INSERT_SQL = """
			insert into "categoryPriceStat" ("categoryId", status, "sampleCount", "medianPrice", "refLowPrice",
			    "refHighPrice", "avgPrice", "sampleProductIds", "methodVersion", "computedAt")
			values (?, ?, ?, ?, ?, ?, ?, ?, ?, clock_timestamp())
			returning
			""" + ROW_COLUMNS;

	private static final RowMapper<CategoryPriceStat> ROW = (rs, rowNum) -> new CategoryPriceStat(values(rs),
			rs.getString("methodVersion"), rs.getObject("computedAt", OffsetDateTime.class).toInstant());

	private final JdbcTemplate jdbc;

	private final NamedParameterJdbcTemplate named;

	CategoryPriceStatQuery(JdbcTemplate jdbc, NamedParameterJdbcTemplate named) {
		this.jdbc = jdbc;
		this.named = named;
	}

	/**
	 * 지금 표본으로 계산한다(저장하지 않음).
	 * @param minSampleCount 이 수 이상이면 ok, 미만이면 insufficient(네 가격 NULL)
	 */
	public CategoryPriceStatValues compute(int categoryId, int minSampleCount) {
		return this.named.queryForObject(COMPUTE_SQL,
				Map.of("categoryId", categoryId, "minSampleCount", minSampleCount), (rs, rowNum) -> values(rs));
	}

	/** 그 카테고리의 현재 통계 행. 없으면 비어 있다. */
	public Optional<CategoryPriceStat> findLatest(int categoryId) {
		return this.jdbc.query(LATEST_SQL, ROW, categoryId).stream().findFirst();
	}

	/** 계산 결과를 새 행으로 넣고 그 행을 돌려준다. 이전 행은 지우지 않는다. */
	public CategoryPriceStat insert(int categoryId, CategoryPriceStatValues values, String methodVersion) {
		List<CategoryPriceStat> rows = this.jdbc.query((connection) -> {
			PreparedStatement ps = connection.prepareStatement(INSERT_SQL);
			ps.setInt(1, categoryId);
			ps.setString(2, values.status());
			ps.setInt(3, values.sampleCount());
			ps.setObject(4, values.medianPrice());
			ps.setObject(5, values.refLowPrice());
			ps.setObject(6, values.refHighPrice());
			ps.setObject(7, values.avgPrice());
			ps.setArray(8, connection.createArrayOf("uuid", values.sampleProductIds().toArray()));
			ps.setString(9, methodVersion);
			return ps;
		}, ROW);
		return rows.get(0);
	}

	private static CategoryPriceStatValues values(ResultSet rs) throws SQLException {
		return new CategoryPriceStatValues(rs.getString("status"), rs.getInt("sampleCount"),
				rs.getObject("medianPrice", Integer.class), rs.getObject("refLowPrice", Integer.class),
				rs.getObject("refHighPrice", Integer.class), rs.getObject("avgPrice", Integer.class),
				uuids(rs.getArray("sampleProductIds")));
	}

	private static List<UUID> uuids(Array array) throws SQLException {
		return Arrays.asList((UUID[]) array.getArray());
	}

}
