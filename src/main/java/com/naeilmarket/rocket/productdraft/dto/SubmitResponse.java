package com.naeilmarket.rocket.productdraft.dto;

import java.util.UUID;

import com.naeilmarket.rocket.productdraft.entity.ProductReview;
import com.naeilmarket.rocket.productdraft.service.ProductReviewService;
import com.naeilmarket.rocket.productdraft.service.ProductReviewService.Submitted;

/**
 * 진열 요청 응답(API 명세서 §6). 진열 요청이 만든 심사 대기의 결과라 {@code status}는 언제나 {@code pending}이다. 같은 키로
 * 다시 요청하면 그 사이 심사가 끝났어도 처음 응답을 그대로 준다. 현재 상태는 등록 건 상세로 확인한다.
 */
public record SubmitResponse(UUID productReviewId, UUID productDraftId, String status, String message) {

	public static SubmitResponse from(Submitted submitted) {
		return new SubmitResponse(submitted.productReviewId(), submitted.productDraftId(),
				ProductReview.STATUS_PENDING, ProductReviewService.SUBMIT_MESSAGE);
	}

}
