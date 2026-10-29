package com.naeilmarket.rocket.productdraft;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ProductReviewRepository extends JpaRepository<ProductReview, UUID> {

	/** 등록 건의 심사 기록. 최근 진열 요청부터. */
	List<ProductReview> findByProductDraftIdOrderBySubmittedAtDescIdDesc(UUID productDraftId);

}
