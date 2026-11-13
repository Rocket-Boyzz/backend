package com.naeilmarket.rocket.productdraft.dto;

import java.time.Instant;
import java.util.UUID;

import com.naeilmarket.rocket.productdraft.entity.ProductReview;

// 반려 사유는 기업 화면에 그대로 보여 준다(08).
public record ReviewResponse(UUID id, String status, String reason, Instant submittedAt, Instant reviewedAt) {

	static ReviewResponse from(ProductReview review) {
		return new ReviewResponse(review.getId(), review.getStatus(), review.getReason(), review.getSubmittedAt(),
				review.getReviewedAt());
	}

}
