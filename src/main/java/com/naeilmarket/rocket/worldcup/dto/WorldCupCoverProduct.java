package com.naeilmarket.rocket.worldcup.dto;

import java.util.UUID;

/**
 * 월드컵 목록 항목의 대표 상품 한 건(ROC-323). 후보 중 월드컵 id로 계산해 고른 2개의 이름과 대표 이미지만 싣는다. 가격·단위·회사명·
 * 브랜드·상품 유형은 싣지 않는다(BR-003). {@code imageUrl}은 장보기와 같은 규칙의 대표 이미지 공개 주소다.
 */
public record WorldCupCoverProduct(UUID id, String name, String imageUrl) {

}
