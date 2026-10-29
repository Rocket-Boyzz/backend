package com.naeilmarket.rocket.shopping;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 진열 상품("product")을 조회 전용으로 읽는다. 엔티티를 두지 않고 SQL로 필요한 컬럼만 읽는다.
 */
@Repository
class ShoppingProductQuery {

	private final NamedParameterJdbcTemplate jdbc;

	ShoppingProductQuery(NamedParameterJdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	List<ShoppingProductItem> findListed() {
		String sql = """
				select id, "productType", "categoryId", name, price, "unitLabel"
				from product
				where status = 'listed'""";
		return this.jdbc.query(sql, new MapSqlParameterSource(),
				(rs, rowNum) -> new ShoppingProductItem(rs.getObject("id", UUID.class), rs.getString("productType"),
						rs.getInt("categoryId"), rs.getString("name"), rs.getInt("price"), rs.getString("unitLabel"),
						null));
	}

}
