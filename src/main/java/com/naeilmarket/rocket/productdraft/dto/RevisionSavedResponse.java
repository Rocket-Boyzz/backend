package com.naeilmarket.rocket.productdraft.dto;

import java.time.Instant;
import java.util.UUID;

import com.naeilmarket.rocket.productdraft.entity.ProductRevision;
import com.naeilmarket.rocket.productdraft.service.ProductDraftService.SavedRevision;

/**
 * 수정본 저장 응답. {@code productCheck}는 이번 저장 때 실행한 문구 검사 결과다(금지어가 있으면 {@code fail}이어도 201).
 */
public record RevisionSavedResponse(UUID id, int revisionNo, ProductCheckResponse productCheck,
		Instant createdAt) {

	public static RevisionSavedResponse from(SavedRevision saved) {
		ProductRevision revision = saved.revision();
		return new RevisionSavedResponse(revision.getId(), revision.getRevisionNo(),
				ProductCheckResponse.from(saved.check()), revision.getCreatedAt());
	}

}
