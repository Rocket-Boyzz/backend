package com.naeilmarket.rocket.category.persistence;

import java.time.Instant;

/**
 * 저장된 {@code categoryPriceStat} 행.
 * @param values 계산 결과(상태·표본 수·네 가격·표본 상품 ID)
 * @param methodVersion 계산한 산식 버전
 * @param computedAt 이 결과를 처음 계산해 저장한 시각(통계 기준 시점)
 */
public record CategoryPriceStat(CategoryPriceStatValues values, String methodVersion, Instant computedAt) {
}
