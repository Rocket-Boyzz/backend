package com.naeilmarket.rocket.shopping.dto;

import java.util.UUID;

/**
 * 장보기 상품 상세(API 명세서 §8). 목록 항목({@link ShoppingProductItem}) 필드에 {@code description}을 더한다.
 *
 * <p>
 * 소비자 응답이라 {@code companyId}·회사명을 넣지 않는다(ROC-114 ADR, BR-003). {@code imageUrl}은 대표 이미지의 공개 주소
 * ({@code rocket.storage.public-base-url} + "/" + storageKey, ROC-121 규칙)다.
 */
public record ShoppingProductDetail(UUID id, String productType, int categoryId, String name, int price,
		String unitLabel, String description, String imageUrl) {

}
