package com.naeilmarket.rocket.productdraft.persistence;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;

import org.springframework.stereotype.Repository;

import com.naeilmarket.rocket.productdraft.entity.ProductDraft;
import com.naeilmarket.rocket.productdraft.entity.ProductReview;
import com.naeilmarket.rocket.productdraft.entity.ProductRevision;

/**
 * 운영자 심사 목록을 커서(keyset)로 읽는다. 정렬은 submittedAt 내림차순, 같으면 id 내림차순이다.
 * 상품명은 심사 대상 수정본의 이름이고, 회사명은 운영자 화면에만 보인다(08).
 * 상태별 건수({@link #countByStatus})도 목록과 같은 조인으로 세어 목록의 status별 결과 수와 맞춘다(ROC-176).
 */
@Repository
public class ProductReviewListQuery {

	// 목록과 건수가 같은 행을 보도록 FROM·조인을 한 곳에 둔다.
	private static final String FROM_REVIEWS = """
			from ProductReview rv
			join ProductDraft d on d.id = rv.productDraftId
			join Company c on c.id = d.companyId
			join ProductRevision r on r.id = rv.productRevisionId
			""";

	private final EntityManager entityManager;

	ProductReviewListQuery(EntityManager entityManager) {
		this.entityManager = entityManager;
	}

	/**
	 * @param status 상태 필터. {@code null}이면 전체
	 * @param companyId 기업 필터. {@code null}이면 전체
	 * @param after 이 위치(submittedAt, id) 다음부터. {@code null}이면 처음부터
	 * @param limit 최대 행 수
	 */
	public List<Row> find(String status, UUID companyId, ProductDraftCursor after, int limit) {
		StringBuilder jpql = new StringBuilder("select rv.id, c.id, c.name, r.name, rv.status, rv.submittedAt ")
			.append(FROM_REVIEWS)
			.append("where 1 = 1");
		if (status != null) {
			jpql.append(" and rv.status = :status");
		}
		if (companyId != null) {
			jpql.append(" and d.companyId = :companyId");
		}
		if (after != null) {
			jpql.append(
					" and (rv.submittedAt < :afterAt or (rv.submittedAt = :afterAt and rv.id < :afterId))");
		}
		jpql.append(" order by rv.submittedAt desc, rv.id desc");

		TypedQuery<Object[]> query = this.entityManager.createQuery(jpql.toString(), Object[].class)
			.setMaxResults(limit);
		if (status != null) {
			query.setParameter("status", status);
		}
		if (companyId != null) {
			query.setParameter("companyId", companyId);
		}
		if (after != null) {
			query.setParameter("afterAt", after.updatedAt()).setParameter("afterId", after.id());
		}
		return query.getResultList()
			.stream()
			.map((row) -> new Row((UUID) row[0], (UUID) row[1], (String) row[2], (String) row[3], (String) row[4],
					(Instant) row[5]))
			.toList();
	}

	/**
	 * 상태별 심사 수. 심사가 없는 상태는 맵에 없다.
	 */
	public Map<String, Long> countByStatus() {
		Map<String, Long> counts = new HashMap<>();
		this.entityManager.createQuery("select rv.status, count(rv) " + FROM_REVIEWS + "group by rv.status",
				Object[].class)
			.getResultList()
			.forEach((row) -> counts.put((String) row[0], (Long) row[1]));
		return counts;
	}

	public record Row(UUID id, UUID companyId, String companyName, String productName, String status,
			Instant submittedAt) {
	}

}
