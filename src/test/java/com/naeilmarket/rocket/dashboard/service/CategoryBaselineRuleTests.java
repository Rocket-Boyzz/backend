package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-199 카테고리 대비 판정(공통 ADR-029·049 제안, ADR 2026-11-04-dashboard-category-baseline): 상품 전환율 윌슨 95% 구간 하한이 같은 세부 카테고리
 * 기존 상품 평균보다 높으면 높음, 상한이 낮으면 낮음, 그 밖은 비슷함이다. 소표본(30명 미만)이거나 기존 평균을 낼 수 없으면 판정 보류다. 비교는 반올림 전
 * 값으로 하고, 경계(하한·상한이 정확히 평균)는 비슷함이다.
 */
class CategoryBaselineRuleTests {

	private final CategoryBaselineRule rule = new CategoryBaselineRule(new SmallSampleRule(30));

	@Test
	@DisplayName("ROC-199: 구간 하한이 기존 평균보다 높으면 높음, 정확히 같으면 비슷함이다")
	void higherNeedsLowerAboveAverage() {
		// 기존 평균 20/100 = 0.2
		assertThat(this.rule.judge(100, new WilsonInterval(0.2000001, 0.5), 100, 20))
			.isEqualTo(CategoryBaselineRule.Code.HIGHER);
		assertThat(this.rule.judge(100, new WilsonInterval(0.2, 0.5), 100, 20))
			.isEqualTo(CategoryBaselineRule.Code.SIMILAR);
	}

	@Test
	@DisplayName("ROC-199: 구간 상한이 기존 평균보다 낮으면 낮음, 정확히 같으면 비슷함이다")
	void lowerNeedsUpperBelowAverage() {
		assertThat(this.rule.judge(100, new WilsonInterval(0.05, 0.1999999), 100, 20))
			.isEqualTo(CategoryBaselineRule.Code.LOWER);
		assertThat(this.rule.judge(100, new WilsonInterval(0.05, 0.2), 100, 20))
			.isEqualTo(CategoryBaselineRule.Code.SIMILAR);
	}

	@Test
	@DisplayName("ROC-199: 구간이 기존 평균을 포함하면 비슷함이다")
	void similarWhenIntervalContainsAverage() {
		assertThat(this.rule.judge(100, new WilsonInterval(0.1, 0.3), 100, 20))
			.isEqualTo(CategoryBaselineRule.Code.SIMILAR);
	}

	@Test
	@DisplayName("ROC-199: 이 상품의 고유 조회자가 30명 미만이면 구간이 평균을 벗어나도 판정 보류다(30명이면 판정한다)")
	void productSmallSampleIsInsufficient() {
		assertThat(this.rule.judge(29, new WilsonInterval(0.5, 0.9), 100, 20))
			.isEqualTo(CategoryBaselineRule.Code.INSUFFICIENT);
		assertThat(this.rule.judge(30, new WilsonInterval(0.5, 0.9), 100, 20))
			.isEqualTo(CategoryBaselineRule.Code.HIGHER);
	}

	@Test
	@DisplayName("ROC-199: 기존 평균의 고유 조회자 합이 30명 미만이거나 0명이면 판정 보류다(30명이면 판정한다)")
	void baselineSmallSampleIsInsufficient() {
		assertThat(this.rule.judge(100, new WilsonInterval(0.5, 0.9), 29, 3))
			.isEqualTo(CategoryBaselineRule.Code.INSUFFICIENT);
		assertThat(this.rule.judge(100, new WilsonInterval(0.5, 0.9), 0, 0))
			.isEqualTo(CategoryBaselineRule.Code.INSUFFICIENT);
		assertThat(this.rule.judge(100, new WilsonInterval(0.5, 0.9), 30, 3))
			.isEqualTo(CategoryBaselineRule.Code.HIGHER);
	}

	@Test
	@DisplayName("ROC-199: 고유 수로 판정한다(20/40 vs 3/30 높음, 4/40 vs 50/100 낮음, 10/40 vs 20/100 비슷함)")
	void judgesFromCounts() {
		assertThat(this.rule.judge(40, 20, 30, 3)).isEqualTo(CategoryBaselineRule.Code.HIGHER);
		assertThat(this.rule.judge(40, 4, 100, 50)).isEqualTo(CategoryBaselineRule.Code.LOWER);
		assertThat(this.rule.judge(40, 10, 100, 20)).isEqualTo(CategoryBaselineRule.Code.SIMILAR);
	}

	@Test
	@DisplayName("ROC-199: 기존 평균이 0이면(구매 0명) 이 상품 구간 하한이 0보다 클 때만 높음이고, 구매가 없으면 비슷함이다")
	void zeroAverage() {
		assertThat(this.rule.judge(40, 5, 100, 0)).isEqualTo(CategoryBaselineRule.Code.HIGHER);
		assertThat(this.rule.judge(40, 0, 100, 0)).isEqualTo(CategoryBaselineRule.Code.SIMILAR);
	}

	@Test
	@DisplayName("ROC-199: 코드·톤: higher positive, lower caution, similar·insufficient neutral")
	void codesAndTones() {
		assertThat(CategoryBaselineRule.Code.HIGHER.code()).isEqualTo("higher");
		assertThat(CategoryBaselineRule.Code.HIGHER.tone()).isEqualTo(JudgementTone.POSITIVE);
		assertThat(CategoryBaselineRule.Code.LOWER.code()).isEqualTo("lower");
		assertThat(CategoryBaselineRule.Code.LOWER.tone()).isEqualTo(JudgementTone.CAUTION);
		assertThat(CategoryBaselineRule.Code.SIMILAR.code()).isEqualTo("similar");
		assertThat(CategoryBaselineRule.Code.SIMILAR.tone()).isEqualTo(JudgementTone.NEUTRAL);
		assertThat(CategoryBaselineRule.Code.INSUFFICIENT.code()).isEqualTo("insufficient");
		assertThat(CategoryBaselineRule.Code.INSUFFICIENT.tone()).isEqualTo(JudgementTone.NEUTRAL);
	}

	@Test
	@DisplayName("ROC-199: ratio = 이 상품 전환율 ÷ 기존 평균, 소수 둘째 자리 HALF_UP 한 번(끝 0 제거). 반올림한 값으로 다시 반올림하지 않는다")
	void ratioRounding() {
		// (10/40) ÷ (20/100)
		assertThat(CategoryBaselineRule.ratio(10, 40, 20, 100).toString()).isEqualTo("1.25");
		assertThat(CategoryBaselineRule.ratio(1, 3, 1, 3).toString()).isEqualTo("1");
		// 0.125 → 0.13(HALF_UP)
		assertThat(CategoryBaselineRule.ratio(1, 8, 1, 1).toString()).isEqualTo("0.13");
		// 정확한 값 1.2349는 1.23이다(셋째 자리 1.235로 먼저 반올림하면 1.24가 된다)
		assertThat(CategoryBaselineRule.ratio(12349, 10000, 1, 1)).isEqualByComparingTo(new BigDecimal("1.23"));
		assertThat(CategoryBaselineRule.ratio(12349, 10000, 1, 1).toString()).isEqualTo("1.23");
		// 전환율이 1을 넘어도(조회 없는 구매) 고유 수 그대로 쓴다
		assertThat(CategoryBaselineRule.ratio(60, 40, 20, 100).toString()).isEqualTo("7.5");
		assertThat(CategoryBaselineRule.ratio(0, 40, 20, 100).toString()).isEqualTo("0");
	}

	@Test
	@DisplayName("ROC-199: ratio는 이 상품 조회자가 0명이거나 기존 조회자가 0명이거나 기존 구매자가 0명이면 null이다")
	void ratioNull() {
		assertThat(CategoryBaselineRule.ratio(0, 0, 20, 100)).isNull();
		assertThat(CategoryBaselineRule.ratio(10, 40, 0, 0)).isNull();
		assertThat(CategoryBaselineRule.ratio(10, 40, 0, 100)).isNull();
	}

}
