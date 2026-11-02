package com.naeilmarket.rocket.productdraft.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.naeilmarket.rocket.productdraft.entity.ProductReview;

public interface ProductReviewRepository extends JpaRepository<ProductReview, UUID> {

	/** 등록 건의 심사 기록. 최근 진열 요청부터. */
	List<ProductReview> findByProductDraftIdOrderBySubmittedAtDescIdDesc(UUID productDraftId);

	/** 등록 건의 가장 최근 진열 요청(목록과 같은 순서의 첫 행). */
	Optional<ProductReview> findFirstByProductDraftIdOrderBySubmittedAtDescIdDesc(UUID productDraftId);

	/**
	 * 심사를 행 잠금(SELECT ... FOR UPDATE)으로 읽는다. 같은 심사를 동시에 승인해도 한 번만 처리하기 위해 쓴다. 기다린 뒤에는
	 * 앞선 트랜잭션이 바꾼 최신 행을 읽는다. 트랜잭션 안에서만 부른다.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select r from ProductReview r where r.id = :id")
	Optional<ProductReview> findByIdForUpdate(@Param("id") UUID id);

}
