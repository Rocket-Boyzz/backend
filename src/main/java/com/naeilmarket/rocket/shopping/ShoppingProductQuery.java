package com.naeilmarket.rocket.shopping;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 진열 상품("product")을 조회 전용으로 읽는다. 엔티티를 두지 않고 SQL로 필요한 컬럼만 읽는다.
 * 필터가 선택이라 SQL을 조건에 따라 만든다(NULL 파라미터 비교는 PostgreSQL이 타입을 정하지 못한다).
 */
@Repository
class ShoppingProductQuery {

	private final NamedParameterJdbcTemplate jdbc;

	ShoppingProductQuery(NamedParameterJdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * @param categoryId 이 카테고리와 정확히 같은 상품만. 하위 카테고리는 포함하지 않는다. {@code null}이면 전체
	 */
	List<ShoppingProductItem> findListed(Integer categoryId) {
		StringBuilder sql = new StringBuilder("""
				select id, "productType", "categoryId", name, price, "unitLabel"
				from product
				where status = 'listed'""");
		MapSqlParameterSource params = new MapSqlParameterSource();
		if (categoryId != null) {
			sql.append(" and \"categoryId\" = :categoryId");
			params.addValue("categoryId", categoryId);
		}
		return this.jdbc.query(sql.toString(), params,
				(rs, rowNum) -> new ShoppingProductItem(rs.getObject("id", UUID.class), rs.getString("productType"),
						rs.getInt("categoryId"), rs.getString("name"), rs.getInt("price"), rs.getString("unitLabel"),
						null));
	}

}
