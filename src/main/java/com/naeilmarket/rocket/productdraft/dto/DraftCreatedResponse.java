package com.naeilmarket.rocket.productdraft.dto;

import java.time.Instant;
import java.util.UUID;

import com.naeilmarket.rocket.productdraft.entity.ProductDraft;

public record DraftCreatedResponse(UUID id, String entryPath, String status, UUID latestProductRevisionId,
		UUID productId, Instant createdAt) {

	public static DraftCreatedResponse from(ProductDraft draft) {
		return new DraftCreatedResponse(draft.getId(), draft.getEntryPath(), draft.getStatus(),
				draft.getLatestProductRevisionId(), draft.getProductId(), draft.getCreatedAt());
	}

}
