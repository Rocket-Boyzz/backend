package com.naeilmarket.rocket.productdraft.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.naeilmarket.rocket.productdraft.entity.ProductRevision;

public record RevisionResponse(UUID id, int revisionNo, String name, Integer categoryId, int price,
		String unitLabel, String keyFeatures, List<String> keywords, String description,
		UUID mainProductImageId, Instant createdAt) {

	static RevisionResponse from(ProductRevision revision) {
		return new RevisionResponse(revision.getId(), revision.getRevisionNo(), revision.getName(),
				revision.getCategoryId(), revision.getPrice(), revision.getUnitLabel(),
				revision.getKeyFeatures(), revision.getKeywords(), revision.getDescription(),
				revision.getMainProductImageId(), revision.getCreatedAt());
	}

}
