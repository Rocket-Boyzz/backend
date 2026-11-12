package com.naeilmarket.rocket.shopping.persistence;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

/**
 * "이 카테고리와 그 아래 모든 하위 카테고리의 상품" 조건을 SQL에 붙인다. 장보기 목록(ROC-125)과 기업 월드컵 후보 조회(ROC-312)가
 * 같은 규칙을 쓰도록 한 곳에 둔다. 상품 테이블 별칭은 {@code p}여야 한다.
 */
public final class CategorySubtreeCondition {

	private static final String PARAM = "categoryId";

	private CategorySubtreeCondition() {
	}

	/**
	 * {@code and p."categoryId" in (…)} 조건과 {@code :categoryId} 파라미터를 더한다.
	 *
	 * <p>
	 * 스키마가 트리 깊이·상품의 카테고리 depth를 강제하지 않아 3단계 조인 대신 재귀로 하위를 모은다. union(중복 제거)이라 잘못된 순환
	 * 데이터가 있어도 끝난다. 없는 카테고리면 빈 집합이라 결과가 비고, 오류로 보지 않는다.
	 */
	public static void append(StringBuilder sql, MapSqlParameterSource params, int categoryId) {
		sql.append(" and p.\"categoryId\" in (with recursive subtree(id) as ("
				+ "select id from category where id = :" + PARAM
				+ " union select c.id from category c join subtree s on c.\"parentCategoryId\" = s.id)"
				+ " select id from subtree)");
		params.addValue(PARAM, categoryId);
	}

}
