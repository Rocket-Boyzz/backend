package com.naeilmarket.rocket.worldcup.dto;

import java.util.UUID;

/**
 * 월드컵 랭킹에 나오는 후보 상품(ROC-290). 소비자에게도 같은 모양으로 주므로 이름·사진만 싣고 회사명·브랜드·상품 유형·소유 기업은 싣지
 * 않는다(BR-003). {@code imageUrl}은 대표 이미지의 공개 주소다.
 */
public record WorldCupRankingProduct(UUID id, String name, String imageUrl) {

}
