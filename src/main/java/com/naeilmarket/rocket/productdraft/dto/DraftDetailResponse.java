package com.naeilmarket.rocket.productdraft.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.naeilmarket.rocket.productdraft.entity.ProductDraft;
import com.naeilmarket.rocket.productdraft.service.ProductDraftService.DraftDetail;

public record DraftDetailResponse(UUID id, String entryPath, String status, UUID productId,
		RevisionResponse latestRevision, ProductCheckResponse latestProductCheck, List<ReviewResponse> reviews,
		Instant updatedAt) {

	public static DraftDetailResponse from(DraftDetail detail) {
		ProductDraft draft = detail.draft();
		return new DraftDetailResponse(draft.getId(), draft.getEntryPath(), draft.getStatus(), draft.getProductId(),
				(detail.latestRevision() != null) ? RevisionResponse.from(detail.latestRevision()) : null,
				(detail.latestCheck() != null) ? ProductCheckResponse.from(detail.latestCheck()) : null,
				detail.reviews().stream().map(ReviewResponse::from).toList(), draft.getUpdatedAt());
	}

}
