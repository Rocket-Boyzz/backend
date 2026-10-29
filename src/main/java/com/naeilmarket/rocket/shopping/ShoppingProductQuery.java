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

	private static final char LIKE_ESCAPE = '\\';

	private final NamedParameterJdbcTemplate jdbc;

	ShoppingProductQuery(NamedParameterJdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * @param categoryId 이 카테고리와 정확히 같은 상품만. 하위 카테고리는 포함하지 않는다. {@code null}이면 전체
	 * @param keyword keywords 원소 중 하나라도 이 글자를 포함하는 상품만(대소문자 무시). {@code null}이면 전체
	 */
	List<ShoppingProductItem> findListed(Integer categoryId, String keyword) {
		StringBuilder sql = new StringBuilder("""
				select id, "productType", "categoryId", name, price, "unitLabel"
				from product
				where status = 'listed'""");
		MapSqlParameterSource params = new MapSqlParameterSource();
		if (categoryId != null) {
			sql.append(" and \"categoryId\" = :categoryId");
			params.addValue("categoryId", categoryId);
		}
		if (keyword != null) {
			// 부분 일치라 GIN(keywords) 인덱스는 쓰지 못한다. 검색어의 %·_·\는 글자 그대로 찾도록 이스케이프한다.
			sql.append(" and exists (select 1 from unnest(keywords) as k(keyword)"
					+ " where k.keyword ilike :keywordPattern escape '" + LIKE_ESCAPE + "')");
			params.addValue("keywordPattern", "%" + escapeLike(keyword) + "%");
		}
		return this.jdbc.query(sql.toString(), params,
				(rs, rowNum) -> new ShoppingProductItem(rs.getObject("id", UUID.class), rs.getString("productType"),
						rs.getInt("categoryId"), rs.getString("name"), rs.getInt("price"), rs.getString("unitLabel"),
						null));
	}

	private static String escapeLike(String value) {
		StringBuilder escaped = new StringBuilder(value.length());
		for (char c : value.toCharArray()) {
			if (c == LIKE_ESCAPE || c == '%' || c == '_') {
				escaped.append(LIKE_ESCAPE);
			}
			escaped.append(c);
		}
		return escaped.toString();
	}

}
