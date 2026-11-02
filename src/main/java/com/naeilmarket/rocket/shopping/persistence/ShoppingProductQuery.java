package com.naeilmarket.rocket.shopping.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import com.naeilmarket.rocket.productimage.storage.ImageStorage;
import com.naeilmarket.rocket.shopping.dto.ShoppingProductDetail;
import com.naeilmarket.rocket.shopping.dto.ShoppingProductItem;

/**
 * 진열 상품("product")을 조회 전용으로 읽는다. 엔티티를 두지 않고 SQL로 필요한 컬럼만 읽는다.
 * 필터가 선택이라 SQL을 조건에 따라 만든다(NULL 파라미터 비교는 PostgreSQL이 타입을 정하지 못한다).
 */
@Repository
public class ShoppingProductQuery {

	private static final char LIKE_ESCAPE = '\\';

	private final NamedParameterJdbcTemplate jdbc;

	private final ImageStorage imageStorage;

	ShoppingProductQuery(NamedParameterJdbcTemplate jdbc, ImageStorage imageStorage) {
		this.jdbc = jdbc;
		this.imageStorage = imageStorage;
	}

	/**
	 * 진열 중인 상품을 listedAt 내림차순, 같으면 id 내림차순으로 읽는다(keyset).
	 * @param categoryId 이 카테고리와 그 아래 모든 하위 카테고리의 상품만. {@code null}이면 전체
	 * @param keyword 상품명 또는 keywords 원소 중 하나라도 이 글자를 포함하는 상품만(대소문자 무시). {@code null}이면 전체
	 * @param after 이 위치 다음부터. {@code null}이면 처음부터
	 * @param limit 최대 행 수
	 */
	public List<ListedRow> findListed(Integer categoryId, String keyword, ShoppingProductCursor after, int limit) {
		StringBuilder sql = new StringBuilder("""
				select p.id, p."productType", p."categoryId", p.name, p.price, p."unitLabel", p."listedAt", i."storageKey"
				from product p join "productImage" i on i.id = p."mainProductImageId"
				where p.status = 'listed'""");
		MapSqlParameterSource params = new MapSqlParameterSource();
		if (categoryId != null) {
			// 스키마가 트리 깊이·상품의 카테고리 depth를 강제하지 않아 3단계 조인 대신 재귀로 하위를 모은다.
			// union(중복 제거)이라 잘못된 순환 데이터가 있어도 끝난다. 없는 카테고리면 빈 집합이다.
			sql.append(" and p.\"categoryId\" in (with recursive subtree(id) as ("
					+ "select id from category where id = :categoryId"
					+ " union select c.id from category c join subtree s on c.\"parentCategoryId\" = s.id)"
					+ " select id from subtree)");
			params.addValue("categoryId", categoryId);
		}
		if (keyword != null) {
			// 부분 일치라 GIN(keywords) 인덱스는 쓰지 못한다. 검색어의 %·_·\는 글자 그대로 찾도록 이스케이프한다.
			// 상품 행에 거는 조건이라 상품명과 keywords가 모두 일치해도 한 번만 나온다.
			sql.append(" and (p.name ilike :keywordPattern escape '" + LIKE_ESCAPE + "'"
					+ " or exists (select 1 from unnest(p.keywords) as k(keyword)"
					+ " where k.keyword ilike :keywordPattern escape '" + LIKE_ESCAPE + "'))");
			params.addValue("keywordPattern", "%" + escapeLike(keyword) + "%");
		}
		if (after != null) {
			sql.append(" and (p.\"listedAt\", p.id) < (:afterListedAt, :afterId)");
			params.addValue("afterListedAt", OffsetDateTime.ofInstant(after.listedAt(), ZoneOffset.UTC))
				.addValue("afterId", after.id());
		}
		sql.append(" order by p.\"listedAt\" desc, p.id desc limit :limit");
		params.addValue("limit", limit);

		return this.jdbc.query(sql.toString(), params,
				(rs, rowNum) -> new ListedRow(
						new ShoppingProductItem(rs.getObject("id", UUID.class), rs.getString("productType"),
								rs.getInt("categoryId"), rs.getString("name"), rs.getInt("price"),
								rs.getString("unitLabel"), imageUrl(rs.getString("storageKey"))),
						rs.getObject("listedAt", OffsetDateTime.class).toInstant()));
	}

	/**
	 * 진열 중인 상품 하나. 없거나 진열 중이 아니면 빈 값.
	 */
	public Optional<ShoppingProductDetail> findListedDetail(UUID productId) {
		String sql = """
				select p.id, p."productType", p."categoryId", p.name, p.price, p."unitLabel", p.description, i."storageKey"
				from product p join "productImage" i on i.id = p."mainProductImageId"
				where p.id = :id and p.status = 'listed'""";
		return this.jdbc
			.query(sql, new MapSqlParameterSource("id", productId),
					(rs, rowNum) -> new ShoppingProductDetail(rs.getObject("id", UUID.class),
							rs.getString("productType"), rs.getInt("categoryId"), rs.getString("name"),
							rs.getInt("price"), rs.getString("unitLabel"), rs.getString("description"),
							imageUrl(rs.getString("storageKey"))))
			.stream()
			.findFirst();
	}

	/**
	 * 대표 이미지 공개 주소. 이미지 업로드 응답과 같은 규칙(rocket.storage.public-base-url + "/" + storageKey)을
	 * 저장소 구현에서 그대로 쓴다. 주소는 DB에 두지 않고 응답할 때 만든다.
	 */
	private String imageUrl(String storageKey) {
		return this.imageStorage.publicUrl(storageKey);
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

	/**
	 * 목록 항목과 커서를 만들 진열 시각. 진열 시각은 응답에 넣지 않는다.
	 */
	public record ListedRow(ShoppingProductItem item, Instant listedAt) {

		public ShoppingProductCursor cursor() {
			return new ShoppingProductCursor(this.listedAt, this.item.id());
		}

	}

}
