package com.naeilmarket.rocket.worldcup.dto;

import java.util.UUID;

/**
 * 월드컵 대진에 나오는 후보 상품 한 건(ROC-288). 소비자가 이름·가격·사진만 보고 고르도록 회사명·브랜드·상품 유형·소유 기업·
 * 상품 설명은 싣지 않는다(BR-003). {@code imageUrl}은 대표 이미지의 공개 주소({@code rocket.storage.public-base-url} + "/" +
 * storageKey)다.
 */
public record ConsumerWorldCupCandidate(UUID id, String name, int price, String unitLabel, String imageUrl) {

}
