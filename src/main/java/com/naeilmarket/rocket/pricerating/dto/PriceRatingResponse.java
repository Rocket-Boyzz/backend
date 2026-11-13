package com.naeilmarket.rocket.pricerating.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * 가격 평가 저장 성공 응답(ROC-314, docs/adr/2026-11-12-price-rating.md). 필드 이름은 {@code "priceRating"} 컬럼 이름과
 * 같다. 성공 응답은 감싸지 않는다.
 * @param rating {@code expensive}·{@code fair}·{@code cheap}
 * @param createdAt 평가를 저장한 서버 시각
 */
public record PriceRatingResponse(UUID virtualOrderId, UUID productId, String rating, Instant createdAt) {
}
