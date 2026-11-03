package com.naeilmarket.rocket.category.persistence;

import java.time.Instant;

/**
 * {@code categoryPriceStat} 행 중 API가 쓰는 칸. 가격은 모두 100g(ml)당 원 단위 정수이고, insufficient이면 {@code null}이다.
 * {@code avgPrice}·{@code sampleProductIds}는 저장만 하고 읽지 않는다(ai 문서 3절).
 * @param refLowPrice 25% 분위수(응답 {@code p25Price})
 * @param refHighPrice 75% 분위수(응답 {@code p75Price})
 */
public record CategoryPriceStat(String status, int sampleCount, Integer medianPrice, Integer refLowPrice,
		Integer refHighPrice, String methodVersion, Instant computedAt) {
}
