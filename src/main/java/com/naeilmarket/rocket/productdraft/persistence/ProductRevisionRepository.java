package com.naeilmarket.rocket.productdraft.persistence;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.naeilmarket.rocket.productdraft.entity.ProductRevision;

public interface ProductRevisionRepository extends JpaRepository<ProductRevision, UUID> {

	/**
	 * 등록 건의 마지막 수정 순번. 수정본이 없으면 0.
	 */
	@Query("select coalesce(max(r.revisionNo), 0) from ProductRevision r where r.productDraftId = :productDraftId")
	int findMaxRevisionNo(@Param("productDraftId") UUID productDraftId);

}
