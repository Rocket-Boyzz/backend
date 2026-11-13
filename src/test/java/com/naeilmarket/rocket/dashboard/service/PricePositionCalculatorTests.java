package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.naeilmarket.rocket.category.persistence.CategoryPriceStatValues;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.PricePosition;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-138 가격 위치(ROC-159 댓글 2026-11-02, ai {@code docs/data/category-price-stat.md} 4절, ADR 2026-11-03-dashboard-judgements):
 * diffRate = (테스트 상품 100g(ml)당 가격 − 카테고리 중앙값) ÷ 중앙값. 테스트 상품의 100g당 가격은 반올림하지 않고, diffRate만 소수 셋째 자리
 * HALF_UP 한 번이다.
 */
class PricePositionCalculatorTests {

	/** ai 문서 4절 파이/케익 표본 13개의 통계. */
	private static final CategoryPriceStatValues PIE_CAKE = new CategoryPriceStatValues("ok", 13, 1863, 1370, 1888,
			1700, List.of());

	@Test
	@DisplayName("ROC-138: 5,000원·240g(100g당 2,083.33원), 중앙값 1,863원 → diffRate 0.118, unitPrice 2,083")
	void documentExample() {
		PricePosition position = calculate(5000, "240", "g", true, "g", PIE_CAKE);

		assertThat(position.diffRate().toString()).isEqualTo("0.118");
		assertThat(position.medianPrice()).isEqualTo(1863);
		assertThat(position.p25Price()).isEqualTo(1370);
		assertThat(position.p75Price()).isEqualTo(1888);
		assertThat(position.unitPrice()).isEqualTo(2083);
		assertThat(position.amountUnit()).isEqualTo("g");
	}

	@ParameterizedTest(name = "[{index}] {0}원·{1} → diffRate {2}, unitPrice {3}")
	@CsvSource({ "1863, 100, 0, 1863", "1500, 100, -0.195, 1500", "3726, 100, 1, 3726", "2001, 100, 0.001, 2001",
			"1999, 100, -0.001, 1999", "4167, 200, 0.118, 2084", "5000, 240.5, 0.116, 2079" })
	@DisplayName("ROC-138: 같은 가격이면 0, 싸면 음수, diffRate는 HALF_UP(±0.0005 → ±0.001), unitPrice는 원 단위 HALF_UP(2,083.5 → 2,084)")
	void diffRateAndUnitPrice(int price, String totalAmount, String diffRate, long unitPrice) {
		// 중앙값 2,000원 기준 경계(2,001·1,999)와 1,863원 기준 값을 함께 본다
		CategoryPriceStatValues stats = (price == 2001 || price == 1999)
				? new CategoryPriceStatValues("ok", 5, 2000, 1500, 2500, 2000, List.of()) : PIE_CAKE;

		PricePosition position = calculate(price, totalAmount, "g", true, "g", stats);

		assertThat(position.diffRate().toString()).isEqualTo(diffRate);
		assertThat(position.unitPrice()).isEqualTo(unitPrice);
	}

	@Test
	@DisplayName("ROC-199: 가격 읽기는 반올림 전 정확한 분수(가격 × 100, 중앙값 × 중량)를 함께 담아 가격 차이 기준과 반올림 없이 비교한다")
	void readingKeepsExactFraction() {
		PriceReading reading = reading(5000, "240", "g", true, "g", PIE_CAKE);

		assertThat(reading.priceTimes100()).isEqualByComparingTo("500000");
		assertThat(reading.medianTimesAmount()).isEqualByComparingTo("447120");
		// 정확한 가격 차이 52,880 ÷ 447,120 = 0.118271...
		assertThat(reading.diffRateAtLeast(new BigDecimal("0.118"))).isTrue();
		assertThat(reading.diffRateAtLeast(new BigDecimal("0.1183"))).isFalse();
		assertThat(reading.diffRateAtLeast(BigDecimal.ZERO)).isTrue();
		// 2,000g · 42,848원은 diffRate 응답이 0.15로 반올림되지만 정확한 값은 0.15 미만이다. 42,849원은 정확히 0.15다
		assertThat(reading(42848, "2000", "g", true, "g", PIE_CAKE).position().diffRate().toString()).isEqualTo("0.15");
		assertThat(reading(42848, "2000", "g", true, "g", PIE_CAKE).diffRateAtLeast(new BigDecimal("0.15"))).isFalse();
		assertThat(reading(42849, "2000", "g", true, "g", PIE_CAKE).diffRateAtLeast(new BigDecimal("0.15"))).isTrue();
	}

	@Test
	@DisplayName("ROC-138: ml 카테고리는 amountUnit ml이다")
	void milliliterCategory() {
		assertThat(calculate(5000, "240", "ml", true, "ml", PIE_CAKE).amountUnit()).isEqualTo("ml");
	}

	@Test
	@DisplayName("ROC-138: 테스트 상품 중량·단위가 없거나(V8 전 승인) 중량이 0 이하거나, 세부 카테고리가 아니거나 없거나, 단위가 다르면 통계를 계산하지 않고 null이다")
	void nullWithoutComparableProduct() {
		assertThat(PricePositionCalculator.calculate(5000, null, null, true, "g", failing())).isNull();
		assertThat(PricePositionCalculator.calculate(5000, new BigDecimal("240"), null, true, "g", failing())).isNull();
		assertThat(PricePositionCalculator.calculate(5000, new BigDecimal("240"), "g", false, "g", failing())).isNull();
		assertThat(PricePositionCalculator.calculate(5000, new BigDecimal("240"), "g", false, null, failing())).isNull();
		assertThat(PricePositionCalculator.calculate(5000, new BigDecimal("240"), "ml", true, "g", failing())).isNull();
		// 전체 중량이 0 이하(V8 CHECK로 생기지 않지만 0으로 나누지 않게 막는다)
		assertThat(PricePositionCalculator.calculate(5000, BigDecimal.ZERO, "g", true, "g", failing())).isNull();
		assertThat(PricePositionCalculator.calculate(5000, new BigDecimal("-240"), "g", true, "g", failing())).isNull();
	}

	@Test
	@DisplayName("ROC-138: 카테고리 통계가 insufficient이거나 중앙값·25%·75% 값이 없거나 중앙값이 0이면 null이다")
	void nullWithoutStats() {
		assertThat(calculate(5000, "240", "g", true, "g",
				new CategoryPriceStatValues("insufficient", 4, null, null, null, null, List.of())))
			.isNull();
		assertThat(calculate(5000, "240", "g", true, "g",
				new CategoryPriceStatValues("ok", 5, null, 1370, 1888, 1700, List.of())))
			.isNull();
		assertThat(calculate(5000, "240", "g", true, "g",
				new CategoryPriceStatValues("ok", 5, 1863, null, 1888, 1700, List.of())))
			.isNull();
		assertThat(calculate(5000, "240", "g", true, "g",
				new CategoryPriceStatValues("ok", 5, 1863, 1370, null, 1700, List.of())))
			.isNull();
		assertThat(calculate(5000, "240", "g", true, "g",
				new CategoryPriceStatValues("ok", 5, 0, 0, 0, 0, List.of())))
			.isNull();
	}

	private static PricePosition calculate(int price, String totalAmount, String productUnit, boolean leaf,
			String categoryUnit, CategoryPriceStatValues stats) {
		PriceReading reading = reading(price, totalAmount, productUnit, leaf, categoryUnit, stats);
		return (reading != null) ? reading.position() : null;
	}

	private static PriceReading reading(int price, String totalAmount, String productUnit, boolean leaf,
			String categoryUnit, CategoryPriceStatValues stats) {
		return PricePositionCalculator.calculate(price, new BigDecimal(totalAmount), productUnit, leaf, categoryUnit,
				() -> stats);
	}

	/** 불리면 실패한다(통계 SQL을 부르지 않아야 하는 경우). */
	private static Supplier<CategoryPriceStatValues> failing() {
		return () -> {
			throw new AssertionError("통계를 계산하면 안 된다");
		};
	}

}
