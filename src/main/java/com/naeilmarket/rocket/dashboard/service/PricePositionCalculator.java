package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.function.Supplier;

import com.naeilmarket.rocket.category.persistence.CategoryPriceStatValues;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.PricePosition;

/**
 * 가격 위치 계산(ROC-138, ADR 2026-11-03-dashboard-judgements). 산식은 ROC-159 댓글(2026-11-02)과 ai
 * {@code docs/data/category-price-stat.md} 4절을 따른다: diffRate = (테스트 상품 100g(ml)당 가격 − {@code medianPrice}) ÷
 * {@code medianPrice}, 테스트 상품 100g(ml)당 가격 = {@code price × 100 ÷ totalAmount}(ROC-123 표본과 같은 식).
 *
 * <ul>
 * <li>테스트 상품의 100g당 가격은 반올림하지 않는다. diffRate는 (price × 100 − median × totalAmount) ÷ (median × totalAmount)를 정확한
 * 분수로 두고 소수 셋째 자리 HALF_UP 한 번만 반올림한다. 나누는 값은 반올림해 저장된 {@code medianPrice}다(ai 문서 4절).</li>
 * <li>{@code unitPrice}는 화면 표시용으로 원 단위 HALF_UP이다. diffRate 계산에는 쓰지 않는다.</li>
 * <li>가격 검토 판정(ROC-199)이 반올림 전 값으로 비교하도록 정확한 분수를 {@link PriceReading}에 함께 담는다.</li>
 * <li>낼 수 없으면 {@code null}이다(이유는 응답·로그에 넣지 않는다): 테스트 상품 중량·단위 없음(V8 전 승인), 세부 카테고리가 아니거나 없음,
 * 테스트 상품 단위 ≠ 카테고리 단위, 통계가 {@code ok}가 아니거나 중앙값·분위수가 없거나 중앙값이 0 이하. 앞의 셋이면 통계를 계산하지 않는다.</li>
 * </ul>
 * 조회 기간·이벤트와 관계없다(상품 현재 가격·중량, 진열 중 수정 없음 BR-018).
 */
final class PricePositionCalculator {

	/** ROC-123 통계의 표본 충분 상태 값. */
	private static final String STATUS_OK = "ok";

	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	private PricePositionCalculator() {
	}

	/**
	 * @param price 테스트 상품 판매 가격(원)
	 * @param totalAmount 테스트 상품 전체 중량. 없으면 {@code null}
	 * @param productUnit 테스트 상품 중량 단위. 없으면 {@code null}
	 * @param leafCategory 테스트 상품 카테고리가 세부 카테고리(depth 3)인가. 카테고리가 없으면 {@code false}
	 * @param categoryUnit 카테고리 단위. 카테고리가 없으면 {@code null}
	 * @param stats 그 카테고리의 통계 계산(저장하지 않음). 앞의 조건을 채울 때만 부른다
	 */
	static PriceReading calculate(int price, BigDecimal totalAmount, String productUnit, boolean leafCategory,
			String categoryUnit, Supplier<CategoryPriceStatValues> stats) {
		if (totalAmount == null || totalAmount.signum() <= 0 || productUnit == null || !leafCategory
				|| !productUnit.equals(categoryUnit)) {
			return null;
		}
		CategoryPriceStatValues values = stats.get();
		if (values == null || !STATUS_OK.equals(values.status()) || values.medianPrice() == null
				|| values.medianPrice() <= 0 || values.refLowPrice() == null || values.refHighPrice() == null) {
			return null;
		}
		BigDecimal per100Numerator = BigDecimal.valueOf(price).multiply(HUNDRED);
		BigDecimal medianTimesAmount = BigDecimal.valueOf(values.medianPrice()).multiply(totalAmount);
		BigDecimal diffRate = ConversionRate.rounded(per100Numerator.subtract(medianTimesAmount), medianTimesAmount);
		long unitPrice = per100Numerator.divide(totalAmount, 0, RoundingMode.HALF_UP).longValueExact();
		return new PriceReading(new PricePosition(diffRate, values.medianPrice(), values.refLowPrice(),
				values.refHighPrice(), unitPrice, productUnit), per100Numerator, medianTimesAmount);
	}

}
