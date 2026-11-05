package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;

import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.PricePosition;

/**
 * 가격 위치와 그 정확한 분수(ROC-199). 응답 {@code diffRate}는 소수 셋째 자리로 반올림된 값이라, 가격 검토 판정이 "반올림 전 값으로 비교한다"는 규칙을 지키려면
 * 반올림 전의 분수가 필요하다. {@code diffRate = (priceTimes100 − medianTimesAmount) ÷ medianTimesAmount}이다.
 * @param position 응답에 싣는 가격 위치
 * @param priceTimes100 테스트 상품 가격 × 100(원). 테스트 상품 100g(ml)당 가격 = 이 값 ÷ 전체 중량
 * @param medianTimesAmount 중앙값(원) × 테스트 상품 전체 중량. 0보다 크다
 */
public record PriceReading(PricePosition position, BigDecimal priceTimes100, BigDecimal medianTimesAmount) {

	/**
	 * 반올림 전 가격 차이가 {@code minDiffRate} 이상인가. 나눗셈 없이 곱해 비교하므로 정확히 기준인 경계에서 오차가 없다.
	 */
	public boolean diffRateAtLeast(BigDecimal minDiffRate) {
		return this.priceTimes100.subtract(this.medianTimesAmount)
			.compareTo(minDiffRate.multiply(this.medianTimesAmount)) >= 0;
	}

}
