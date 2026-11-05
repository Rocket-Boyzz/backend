package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;
import java.math.RoundingMode;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.PricePosition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * ROC-199 가격 검토 방향 판정(공통 ADR-029 제안, ADR 2026-11-04-dashboard-category-baseline): 카테고리 대비 반응이 낮고 카테고리 중앙값 대비 가격 차이가 설정
 * {@code rocket.dashboard.price-check-diff-rate}(0.15) 이상이면 "가격 먼저 점검"이다. 비교는 반올림 전 값으로 한다.
 */
class PriceCheckRuleTests {

	private final PriceCheckRule rule = new PriceCheckRule(new BigDecimal("0.15"));

	@Test
	@DisplayName("ROC-199: 기준 비율이 0 미만이거나 없으면 기동하지 않는다(0은 허용)")
	void rejectsNegativeOrMissingThreshold() {
		assertThatIllegalArgumentException().isThrownBy(() -> new PriceCheckRule(new BigDecimal("-0.01")))
			.withMessageContaining("rocket.dashboard.price-check-diff-rate");
		assertThatIllegalArgumentException().isThrownBy(() -> new PriceCheckRule(null));
		assertThat(new PriceCheckRule(BigDecimal.ZERO).minDiffRate()).isEqualByComparingTo("0");
	}

	@Test
	@DisplayName("ROC-199: 반응이 낮고 가격 차이가 기준 이상이면 가격 먼저 점검, 미만이면 점검 신호 없음이다")
	void lowReactionChecksPriceDifference() {
		// 중앙값 1,863원 · 240g: 5,200원은 +16.3%, 5,000원은 +11.8%
		assertThat(this.rule.check(CategoryBaselineRule.Code.LOWER, reading(5200, 240, 1863)))
			.isEqualTo(PriceCheckRule.Code.CHECK_PRICE);
		assertThat(this.rule.check(CategoryBaselineRule.Code.LOWER, reading(5000, 240, 1863)))
			.isEqualTo(PriceCheckRule.Code.NO_SIGNAL);
	}

	@Test
	@DisplayName("ROC-199: 가격 차이가 정확히 기준이면 점검이고, 반올림하면 기준과 같아지는 15% 미만 값은 점검이 아니다")
	void boundaryUsesUnroundedDifference() {
		// 2,000g, 중앙값 1,863원: 42,849원은 정확히 +15%, 42,848원은 +14.9973%(응답 diffRate는 0.15로 반올림)
		assertThat(this.rule.check(CategoryBaselineRule.Code.LOWER, reading(42849, 2000, 1863)))
			.isEqualTo(PriceCheckRule.Code.CHECK_PRICE);
		assertThat(this.rule.check(CategoryBaselineRule.Code.LOWER, reading(42848, 2000, 1863)))
			.isEqualTo(PriceCheckRule.Code.NO_SIGNAL);
		assertThat(reading(42848, 2000, 1863).position().diffRate().toString()).isEqualTo("0.15");
	}

	@Test
	@DisplayName("ROC-199: 반응이 낮지 않으면(높음·비슷함) 가격이 높아도 점검 신호 없음이다")
	void notLowReactionHasNoSignal() {
		assertThat(this.rule.check(CategoryBaselineRule.Code.HIGHER, reading(5200, 240, 1863)))
			.isEqualTo(PriceCheckRule.Code.NO_SIGNAL);
		assertThat(this.rule.check(CategoryBaselineRule.Code.SIMILAR, reading(5200, 240, 1863)))
			.isEqualTo(PriceCheckRule.Code.NO_SIGNAL);
	}

	@Test
	@DisplayName("ROC-199: 카테고리 판정이 보류거나 가격 위치가 없으면 판정 보류다")
	void insufficientWithoutCategoryJudgementOrPricePosition() {
		assertThat(this.rule.check(CategoryBaselineRule.Code.INSUFFICIENT, reading(5200, 240, 1863)))
			.isEqualTo(PriceCheckRule.Code.INSUFFICIENT);
		assertThat(this.rule.check(CategoryBaselineRule.Code.LOWER, null)).isEqualTo(PriceCheckRule.Code.INSUFFICIENT);
		assertThat(this.rule.check(CategoryBaselineRule.Code.SIMILAR, null))
			.isEqualTo(PriceCheckRule.Code.INSUFFICIENT);
	}

	@Test
	@DisplayName("ROC-199: 코드·톤: check_price caution, no_signal·insufficient neutral. 기준 0이면 중앙값과 같거나 비싼 상품은 점검이다")
	void codesTonesAndZeroThreshold() {
		assertThat(PriceCheckRule.Code.CHECK_PRICE.code()).isEqualTo("check_price");
		assertThat(PriceCheckRule.Code.CHECK_PRICE.tone()).isEqualTo(JudgementTone.CAUTION);
		assertThat(PriceCheckRule.Code.NO_SIGNAL.code()).isEqualTo("no_signal");
		assertThat(PriceCheckRule.Code.NO_SIGNAL.tone()).isEqualTo(JudgementTone.NEUTRAL);
		assertThat(PriceCheckRule.Code.INSUFFICIENT.code()).isEqualTo("insufficient");
		assertThat(PriceCheckRule.Code.INSUFFICIENT.tone()).isEqualTo(JudgementTone.NEUTRAL);
		PriceCheckRule zero = new PriceCheckRule(BigDecimal.ZERO);
		// 중앙값 1,863원 · 100g: 1,863원이면 차이 0
		assertThat(zero.check(CategoryBaselineRule.Code.LOWER, reading(1863, 100, 1863)))
			.isEqualTo(PriceCheckRule.Code.CHECK_PRICE);
		assertThat(zero.check(CategoryBaselineRule.Code.LOWER, reading(1500, 100, 1863)))
			.isEqualTo(PriceCheckRule.Code.NO_SIGNAL);
	}

	/** 정확한 분수 (가격 × 100 − 중앙값 × 중량) ÷ (중앙값 × 중량)을 그대로 담은 가격 읽기. 응답 diffRate는 반올림 값이다. */
	private static PriceReading reading(int price, int totalAmount, int median) {
		BigDecimal numerator = BigDecimal.valueOf(price).multiply(BigDecimal.valueOf(100));
		BigDecimal medianTimesAmount = BigDecimal.valueOf(median).multiply(BigDecimal.valueOf(totalAmount));
		BigDecimal diffRate = ConversionRate.rounded(numerator.subtract(medianTimesAmount), medianTimesAmount);
		long unitPrice = numerator.divide(BigDecimal.valueOf(totalAmount), 0, RoundingMode.HALF_UP).longValue();
		return new PriceReading(new PricePosition(diffRate, median, median - 400, median + 400, unitPrice, "g"),
				numerator, medianTimesAmount);
	}

}
