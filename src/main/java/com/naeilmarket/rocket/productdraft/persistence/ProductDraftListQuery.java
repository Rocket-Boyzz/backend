package com.naeilmarket.rocket.productdraft.persistence;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;

import org.springframework.stereotype.Repository;

import com.naeilmarket.rocket.productdraft.dto.ProductDraftListItem;
import com.naeilmarket.rocket.productdraft.entity.ProductDraft;
import com.naeilmarket.rocket.productdraft.entity.ProductRevision;

/**
 * 기업의 등록 건 목록을 커서(keyset)로 읽는다. 정렬은 updatedAt 내림차순, 같으면 id 내림차순이다.
 * 상태 필터와 커서가 선택이라 JPQL을 조건에 따라 만든다(NULL 파라미터 비교는 PostgreSQL이 타입을 정하지 못한다).
 */
@Repository
public class ProductDraftListQuery {

	private final EntityManager entityManager;

	ProductDraftListQuery(EntityManager entityManager) {
		this.entityManager = entityManager;
	}

	/**
	 * @param companyId 토큰의 기업 ID. 다른 기업 등록 건은 조회 조건에서 빠진다.
	 * @param status 상태 필터. {@code null}이면 전체
	 * @param after 이 위치 다음부터. {@code null}이면 처음부터
	 * @param limit 최대 행 수
	 */
	public List<ProductDraftListItem> find(UUID companyId, String status, ProductDraftCursor after, int limit) {
		StringBuilder jpql = new StringBuilder("""
				select d.id, d.entryPath, d.status, r.name, r.price, d.productId, d.updatedAt
				from ProductDraft d left join ProductRevision r on r.id = d.latestProductRevisionId
				where d.companyId = :companyId""");
		if (status != null) {
			jpql.append(" and d.status = :status");
		}
		if (after != null) {
			jpql.append(" and (d.updatedAt < :afterUpdatedAt or (d.updatedAt = :afterUpdatedAt and d.id < :afterId))");
		}
		jpql.append(" order by d.updatedAt desc, d.id desc");

		TypedQuery<Object[]> query = this.entityManager.createQuery(jpql.toString(), Object[].class)
			.setParameter("companyId", companyId)
			.setMaxResults(limit);
		if (status != null) {
			query.setParameter("status", status);
		}
		if (after != null) {
			query.setParameter("afterUpdatedAt", after.updatedAt()).setParameter("afterId", after.id());
		}
		return query.getResultList()
			.stream()
			.map((row) -> new ProductDraftListItem((UUID) row[0], (String) row[1], (String) row[2], (String) row[3],
					(Integer) row[4], (UUID) row[5], (Instant) row[6]))
			.toList();
	}

}
