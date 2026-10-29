package com.naeilmarket.rocket.productdraft.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.naeilmarket.rocket.productdraft.entity.ProductReview;
import com.naeilmarket.rocket.productdraft.service.ProductReviewService.ReviewDetail;

/**
 * 심사 상세. 명세(§7)에 응답 예시가 없어 정한 모양이다(ADR 2026-10-29-product-review-submit-approve).
 * {@code mainProductImage}의 URL은 이미지 저장소 URL 규칙(ROC-121)이 생긴 뒤에 붙인다.
 */
public record ReviewDetailResponse(UUID id, String status, Instant submittedAt, Instant reviewedAt,
		String reason, CompanySummary company, UUID productDraftId, RevisionResponse revision,
		ImageResponse mainProductImage, ProductCheckResponse latestProductCheck, List<HistoryItem> history) {

	public static ReviewDetailResponse from(ReviewDetail detail) {
		ProductReview review = detail.review();
		return new ReviewDetailResponse(review.getId(), review.getStatus(), review.getSubmittedAt(),
				review.getReviewedAt(), review.getReason(), CompanySummary.from(detail.company()),
				review.getProductDraftId(), RevisionResponse.from(detail.revision()),
				ImageResponse.from(detail.image()),
				(detail.latestCheck() != null) ? ProductCheckResponse.from(detail.latestCheck()) : null,
				detail.history().stream().map(HistoryItem::from).toList());
	}

}
