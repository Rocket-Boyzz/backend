package com.naeilmarket.rocket.productdraft.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * 등록 건 목록 항목(API 명세서 §6). {@code name}·{@code price}는 최신 수정본의 값이고, 수정본이 없으면 {@code null}이다.
 */
public record ProductDraftListItem(UUID id, String entryPath, String status, String name, Integer price,
		UUID productId, Instant updatedAt) {

}
