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
	 * 주문 품목. 상품명·제시 가격·수량은 주문 당시 스냅샷이다. {@code imageUrl}·{@code productStatus}는 주문 당시가 아니라
	 * 지금 상품의 값이다(ROC-309, 공통 ADR-071 결정 8).
	 * @param imageUrl 지금 대표 이미지의 공개 주소(장보기 상품 응답과 같은 규칙). 대표 이미지가 없으면 {@code null}
	 * @param productStatus 지금 진열 상태 {@code listed}·{@code hidden}({@code product.status})
	 * @param productType 상품 종류 {@code existing}(기존)·{@code upcoming}(테스트 상품)({@code product."productType"}, 장보기
	 * 상품 응답과 같은 이름·값). 가격 평가는 {@code upcoming}만 받는다(ROC-314)
	 * @param priceRating 이 주문 품목에 낸 내 가격 평가 {@code expensive}·{@code fair}·{@code cheap}. 평가하지 않았으면
	 * {@code null}이고 키는 남는다(ROC-314, 화면이 평가한 상품을 숨기는 데 쓴다)
	 */
	public record Item(UUID productId, String productName, int presentedPrice, int quantity, String imageUrl,
			String productStatus, String productType, String priceRating) {
	}

}
