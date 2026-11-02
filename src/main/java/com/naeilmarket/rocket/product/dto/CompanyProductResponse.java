package com.naeilmarket.rocket.product.dto;

import java.time.Instant;
import java.util.UUID;

import com.naeilmarket.rocket.product.entity.Product;

/**
 * 자사 상품 응답(API 명세서 §7 상품 내리기). {@code listedAt}은 처음 진열된 시각 = 반응 수집 시작일이라 내려도 바뀌지 않는다.
 * {@code productDraftId}는 이 상품을 만든 등록 건이다.
 */
public record CompanyProductResponse(UUID id, String name, int price, String status, Instant listedAt,
		UUID productDraftId) {

	/**
	 * @param productDraftId 이 상품을 만든 등록 건. 등록 건과 이어지지 않은 상품이면 {@code null}
	 */
	public static CompanyProductResponse from(Product product, UUID productDraftId) {
		return new CompanyProductResponse(product.getId(), product.getName(), product.getPrice(),
				product.getStatus(), product.getListedAt(), productDraftId);
	}

}
