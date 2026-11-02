package com.naeilmarket.rocket.productdraft.persistence;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.naeilmarket.rocket.productdraft.entity.ProductDraft;

public interface ProductDraftRepository extends JpaRepository<ProductDraft, UUID> {

	/**
	 * 등록 건을 행 잠금(SELECT ... FOR UPDATE)으로 읽는다. 같은 등록 건에 수정본을 동시에 저장해도 revisionNo를 차례로
	 * 매기기 위해 쓴다. 트랜잭션 안에서만 부른다.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select d from ProductDraft d where d.id = :id")
	Optional<ProductDraft> findByIdForUpdate(@Param("id") UUID id);

	/**
	 * 진열 상품을 만든 등록 건. {@code productDraft.productId}는 유일하다(V1). 기존 상품(existing)이나 등록 건과 이어지지 않은 상품이면
	 * 비어 있다.
	 */
	Optional<ProductDraft> findByProductId(UUID productId);

}
