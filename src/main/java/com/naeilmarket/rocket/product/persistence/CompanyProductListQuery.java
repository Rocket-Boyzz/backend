package com.naeilmarket.rocket.product.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import com.naeilmarket.rocket.product.dto.CompanyProductListItem;
import com.naeilmarket.rocket.productimage.storage.ImageStorage;
import com.naeilmarket.rocket.shopping.persistence.ShoppingProductCursor;

/**
 * 기업의 자사 상품 목록을 조회 전용으로 읽는다(ROC-194). 목록에 필요한 컬럼만 SQL 한 번으로 가져와 상품마다 다시 조회하지 않는다
 * (N+1 없음): 대표 이미지·카테고리(상위 두 단계까지)·등록 건을 조인한다.
 */
@Repository
public class CompanyProductListQuery {

	private final NamedParameterJdbcTemplate jdbc;

	private final ImageStorage imageStorage;

	CompanyProductListQuery(NamedParameterJdbcTemplate jdbc, ImageStorage imageStorage) {
		this.jdbc = jdbc;
		this.imageStorage = imageStorage;
	}

	/**
	 * 기업의 상품(진열 중·내림)을 listedAt 내림차순, 같으면 id 내림차순으로 읽는다(keyset).
	 * @param companyId 토큰의 기업 ID. 다른 기업의 상품과 기업과 연결되지 않은 기존 상품(companyId NULL)은 조건에서 빠진다
	 * @param after 이 위치 다음부터. {@code null}이면 처음부터
	 * @param limit 최대 행 수
	 */
	public List<CompanyProductListItem> find(UUID companyId, ShoppingProductCursor after, int limit) {
		// 카테고리 이름은 상품이 붙은 카테고리(c)에서 두 단계 위(g)까지 거슬러 올라가 대 > 중 > 소 순서로 잇는다. 상품이 중분류·대분류에
		// 붙어 있으면(스키마가 막지 않는다) 없는 상위 단계는 NULL이라 concat_ws가 건너뛴다. productDraft.productId는 유일해 행이 늘지 않는다.
		StringBuilder sql = new StringBuilder("""
				select p.id, p.name, p.price, p.status, p."listedAt", p."hiddenAt", d.id as "productDraftId",
				       concat_ws(' > ', g.name, m.name, c.name) as "categoryPath", i."storageKey"
				from product p
				join "productImage" i on i.id = p."mainProductImageId"
				join category c on c.id = p."categoryId"
				left join category m on m.id = c."parentCategoryId"
				left join category g on g.id = m."parentCategoryId"
				left join "productDraft" d on d."productId" = p.id
				where p."companyId" = :companyId""");
		MapSqlParameterSource params = new MapSqlParameterSource("companyId", companyId);
		if (after != null) {
			sql.append(" and (p.\"listedAt\", p.id) < (:afterListedAt, :afterId)");
			params.addValue("afterListedAt", OffsetDateTime.ofInstant(after.listedAt(), ZoneOffset.UTC))
				.addValue("afterId", after.id());
		}
		sql.append(" order by p.\"listedAt\" desc, p.id desc limit :limit");
		params.addValue("limit", limit);

		return this.jdbc.query(sql.toString(), params,
				(rs, rowNum) -> new CompanyProductListItem(rs.getObject("id", UUID.class), rs.getString("name"),
						rs.getInt("price"), rs.getString("status"), instant(rs.getObject("listedAt", OffsetDateTime.class)),
						rs.getObject("productDraftId", UUID.class),
						instant(rs.getObject("hiddenAt", OffsetDateTime.class)), rs.getString("categoryPath"),
						this.imageStorage.publicUrl(rs.getString("storageKey"))));
	}

	private static Instant instant(OffsetDateTime time) {
		return (time != null) ? time.toInstant() : null;
	}

}
