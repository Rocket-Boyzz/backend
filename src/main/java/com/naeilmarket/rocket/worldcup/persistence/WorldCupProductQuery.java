package com.naeilmarket.rocket.worldcup.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import com.naeilmarket.rocket.productimage.storage.ImageStorage;
import com.naeilmarket.rocket.shopping.persistence.CategorySubtreeCondition;
import com.naeilmarket.rocket.shopping.persistence.ShoppingProductCursor;
import com.naeilmarket.rocket.shopping.search.SearchText;
import com.naeilmarket.rocket.worldcup.dto.WorldCupCandidateItem;

/**
 * 월드컵 후보 상품을 조회 전용으로 읽는다(ROC-287). 후보 목록(기업이 고를 상품)과 등록 때 후보를 검증할 상품 행을 읽는다.
 */
@Repository
public class WorldCupProductQuery {

	private static final char LIKE_ESCAPE = '\\';

	private final NamedParameterJdbcTemplate jdbc;

	private final ImageStorage imageStorage;

	WorldCupProductQuery(NamedParameterJdbcTemplate jdbc, ImageStorage imageStorage) {
		this.jdbc = jdbc;
		this.imageStorage = imageStorage;
	}

	/**
	 * 후보로 고를 수 있는 진열 중 상품을 listedAt 내림차순, 같으면 id 내림차순으로 읽는다(keyset).
	 * @param companyId 토큰의 기업 ID. {@code upcoming}이면 이 기업의 테스트 상품만, {@code existing}이면 쓰지 않는다
	 * @param type {@code upcoming} 또는 {@code existing}(product.productType 값)
	 * @param categoryId 이 카테고리와 그 아래 모든 하위 카테고리의 상품만(장보기 목록과 같은 규칙, {@link CategorySubtreeCondition}).
	 * 없는 카테고리면 빈 목록. {@code null}이면 카테고리와 상관없이 전체
	 * @param keyword {@link SearchText#normalize}를 거친 검색어. 상품명을 같은 규칙으로 바꾼 값에 부분 일치. {@code null}이면 전체
	 * @param after 이 위치 다음부터. {@code null}이면 처음부터
	 * @param limit 최대 행 수
	 */
	public List<Row> find(UUID companyId, String type, Integer categoryId, String keyword,
			ShoppingProductCursor after, int limit) {
		StringBuilder sql = new StringBuilder("""
				select p.id, p.name, p.price, p."unitLabel", p."productType", p."categoryId", p."listedAt", i."storageKey"
				from product p join "productImage" i on i.id = p."mainProductImageId"
				where p.status = 'listed' and p."productType" = :type""");
		MapSqlParameterSource params = new MapSqlParameterSource("type", type);
		if ("upcoming".equals(type)) {
			// 테스트 상품은 자사 것만. 기존 상품은 회사와 무관하다.
			sql.append(" and p.\"companyId\" = :companyId");
			params.addValue("companyId", companyId);
		}
		if (categoryId != null) {
			CategorySubtreeCondition.append(sql, params, categoryId);
		}
		if (keyword != null) {
			// 장보기 검색(ROC-284)의 이름 정규화와 같은 규칙(소문자, 공백 제거)으로 비교한다. 동의어·오타 교정은 쓰지 않는다.
			sql.append(" and lower(regexp_replace(p.name, :whitespace, '', 'g')) like :pattern escape '\\'");
			params.addValue("whitespace", SearchText.WHITESPACE_CLASS)
				.addValue("pattern", "%" + escapeLike(keyword) + "%");
		}
		if (after != null) {
			sql.append(" and (p.\"listedAt\", p.id) < (:afterListedAt, :afterId)");
			params.addValue("afterListedAt", OffsetDateTime.ofInstant(after.listedAt(), ZoneOffset.UTC))
				.addValue("afterId", after.id());
		}
		sql.append(" order by p.\"listedAt\" desc, p.id desc limit :limit");
		params.addValue("limit", limit);

		return this.jdbc.query(sql.toString(), params,
				(rs, rowNum) -> new Row(
						new WorldCupCandidateItem(rs.getObject("id", UUID.class), rs.getString("name"),
								rs.getInt("price"), rs.getString("unitLabel"),
								this.imageStorage.publicUrl(rs.getString("storageKey")), rs.getString("productType"),
								rs.getInt("categoryId")),
						rs.getObject("listedAt", OffsetDateTime.class).toInstant()));
	}

	/**
	 * 후보 검증에 쓸 상품 행. 없는 ID는 결과에 없다. 상태(listed·hidden)와 상관없이 읽는다.
	 *
	 * <p>
	 * <b>상품 행을 {@code FOR SHARE}로 잠그고 id 순으로 읽는다</b>(ROC-299). 상품을 내리는 요청은 상품 행을 {@code FOR NO KEY UPDATE}로
	 * 잠그므로, 이 읽기가 "진열 중"이라고 본 상품은 이 트랜잭션이 끝나기 전에는 내려가지 않는다. 내리는 요청이 먼저였다면 그 커밋을
	 * 기다렸다가 내려간 상태를 읽어 후보로 쓰지 못한다. 잠그지 않으면 월드컵을 만드는 중에 상품이 내려가, 내리는 요청이 아직 보이지 않는
	 * 새 후보를 닫지 못한 채 내려간 상품이 든 열린 월드컵이 커밋된다. 잠금 순서는 상품 행 → (새로 만드는 월드컵·후보 행)이고, 상품 행끼리는
	 * id 오름차순이다. 반드시 트랜잭션 안에서 불러야 한다.
	 */
	public Map<UUID, ProductRow> findProducts(Collection<UUID> ids) {
		if (ids.isEmpty()) {
			return Map.of();
		}
		List<ProductRow> rows = this.jdbc.query("""
				select id, "productType", "companyId", status from product where id in (:ids)
				order by id
				for share""", new MapSqlParameterSource("ids", ids),
				(rs, rowNum) -> new ProductRow(rs.getObject("id", UUID.class), rs.getString("productType"),
						rs.getObject("companyId", UUID.class), rs.getString("status")));
		Map<UUID, ProductRow> byId = new HashMap<>();
		rows.forEach((row) -> byId.put(row.id(), row));
		return byId;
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

	/** 목록 항목과 커서를 만들 진열 시각. 진열 시각은 응답에 넣지 않는다. */
	public record Row(WorldCupCandidateItem item, Instant listedAt) {

		public ShoppingProductCursor cursor() {
			return new ShoppingProductCursor(this.listedAt, this.item.id());
		}

	}

	/** 후보 검증용 상품 행. {@code companyId}는 기존 상품이면 {@code null}이다. */
	public record ProductRow(UUID id, String productType, UUID companyId, String status) {

		public boolean isListed() {
			return "listed".equals(this.status);
		}

	}

}
