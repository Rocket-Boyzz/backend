package com.naeilmarket.rocket.worldcup.dto;

import java.util.UUID;

/**
 * 월드컵 후보로 고를 수 있는 상품 한 건(ROC-287, 공통 ADR-070 제안). 회사명·브랜드·소유 기업 ID는 싣지 않는다.
 * {@code imageUrl}은 대표 이미지의 공개 주소({@code rocket.storage.public-base-url} + "/" + storageKey)이고
 * {@code productType}은 {@code upcoming}(자사 테스트 상품) 또는 {@code existing}(기존 상품)이다.
 * {@code categoryId}는 상품이 달린 카테고리 id다(ROC-312, 카테고리 필터 화면이 카테고리 이름을 찾을 때 쓴다. 필터와 달리 하위
 * 카테고리를 풀지 않은 상품 자신의 카테고리다).
 */
public record WorldCupCandidateItem(UUID id, String name, int price, String unitLabel, String imageUrl,
		String productType, int categoryId) {

}
