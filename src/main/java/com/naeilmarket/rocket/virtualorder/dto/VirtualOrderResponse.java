package com.naeilmarket.rocket.virtualorder.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 저장한 가상 주문(API 명세서 §8). 필드 이름은 virtualOrder·virtualOrderItem 컬럼 이름과 같다.
 * {@code id}는 구매 이벤트(virtual_purchase)의 {@code virtualOrderId}가 된다(ROC-117, 공통 ADR-028).
 */
public record VirtualOrderResponse(UUID id, String orderNo, String purchasePath, long totalAmount, String payLabel,
		List<Item> items, Instant createdAt) {

	/**
	 * 주문 당시 상품명·제시 가격 스냅샷.
	 */
	public record Item(UUID productId, String productName, int presentedPrice, int quantity) {
	}

}
