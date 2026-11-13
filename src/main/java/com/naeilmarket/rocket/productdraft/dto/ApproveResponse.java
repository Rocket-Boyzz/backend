package com.naeilmarket.rocket.productdraft.dto;

import java.time.Instant;
import java.util.UUID;

import com.naeilmarket.rocket.productdraft.service.ProductReviewService.Approved;

/**
 * 승인 응답(API 명세서 §7). {@code listedAt}은 진열 시각 = 반응 수집 시작일이다.
 */
public record ApproveResponse(UUID productReviewId, String status, String productDraftStatus, UUID productId,
		Instant listedAt) {

	public static ApproveResponse from(Approved approved) {
		return new ApproveResponse(approved.review().getId(), approved.review().getStatus(),
				approved.draft().getStatus(), approved.product().getId(), approved.product().getListedAt());
	}

}
