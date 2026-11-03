package com.naeilmarket.rocket.category.dto;

import java.time.Instant;

import com.naeilmarket.rocket.category.persistence.CategoryPriceStat;
import com.naeilmarket.rocket.category.persistence.CategoryPriceStatValues;

/**
 * 카테고리 가격 참고 통계 응답(API 명세서 §5 #10, Jira ROC-123, ADR 2026-11-03-category-price-stats). 필드 이름은 Jira와 프론트
 * ROC-179가 쓰는 이름이다.
 *
 * <p>
 * 가격 세 개는 100g(ml)당 원 단위 정수이고, {@code status}가 {@code insufficient}(표본 5개 미만)이면 키를 빼지 않고 {@code null}로
 * 준다. 이때도 {@code sampleCount}(0 포함)는 채운다. {@code amountUnit}(g·ml)은 "100g당/100ml당" 표시용으로 Jira 필드 뒤에 더했다
 * (ROC-159 댓글 제안).
 * @param p25Price DB {@code refLowPrice}(25% 분위수)
 * @param p75Price DB {@code refHighPrice}(75% 분위수)
 * @param computedAt 계산 시각(통계 기준 시점, ISO 8601 UTC)
 */
public record CategoryPriceStatsResponse(int categoryId, String status, int sampleCount, Integer medianPrice,
		Integer p25Price, Integer p75Price, String methodVersion, Instant computedAt, String amountUnit) {

	public static CategoryPriceStatsResponse of(int categoryId, CategoryPriceStat stat, String amountUnit) {
		CategoryPriceStatValues values = stat.values();
		return new CategoryPriceStatsResponse(categoryId, values.status(), values.sampleCount(), values.medianPrice(),
				values.refLowPrice(), values.refHighPrice(), stat.methodVersion(), stat.computedAt(), amountUnit);
	}

}
