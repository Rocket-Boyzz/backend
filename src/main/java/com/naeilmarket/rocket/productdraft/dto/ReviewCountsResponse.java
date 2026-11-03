package com.naeilmarket.rocket.productdraft.dto;

import com.naeilmarket.rocket.productdraft.service.ProductReviewService.ReviewCounts;

/**
 * 운영자 심사 상태별 건수(ROC-176, ADR 2026-11-03-product-review-counts). 심사가 없는 상태도 0으로 싣는다.
 */
public record ReviewCountsResponse(long pending, long approved, long rejected) {

	public static ReviewCountsResponse from(ReviewCounts counts) {
		return new ReviewCountsResponse(counts.pending(), counts.approved(), counts.rejected());
	}

}
