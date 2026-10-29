package com.naeilmarket.rocket.productdraft.dto;

import java.time.Instant;
import java.util.UUID;

import com.naeilmarket.rocket.productdraft.entity.ProductReview;

public record HistoryItem(UUID id, String status, String reason, Instant submittedAt, Instant reviewedAt) {

	static HistoryItem from(ProductReview review) {
		return new HistoryItem(review.getId(), review.getStatus(), review.getReason(), review.getSubmittedAt(),
				review.getReviewedAt());
	}

}
