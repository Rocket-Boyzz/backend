package com.naeilmarket.rocket.shopping.dto;

import java.util.UUID;

/**
 * 장보기 상품 상세(API 명세서 §8). 목록 항목({@link ShoppingProductItem}) 필드에 {@code description}을 더한다.
 *
 * <p>
 * 소비자 응답이라 {@code companyId}·회사명을 넣지 않는다(ROC-114 ADR, BR-003). {@code imageUrl}은 이미지 주소 생성 규칙(ROC-121)이
 * 붙기 전까지 항상 {@code null}이다.
 */
public record ShoppingProductDetail(UUID id, String productType, int categoryId, String name, int price,
		String unitLabel, String description, String imageUrl) {

}
