package com.naeilmarket.rocket.productdraft.dto;

import java.util.UUID;

import com.naeilmarket.rocket.productdraft.service.ProductReviewService.Rejected;

/**
 * 반려 응답(API 명세서 §7). 사유는 기업의 등록 건 상세 {@code reviews[].reason}과 운영자 상세로 본다.
 */
public record RejectResponse(UUID productReviewId, String status, String productDraftStatus) {

	public static RejectResponse from(Rejected rejected) {
		return new RejectResponse(rejected.review().getId(), rejected.review().getStatus(),
				rejected.draft().getStatus());
	}

}
