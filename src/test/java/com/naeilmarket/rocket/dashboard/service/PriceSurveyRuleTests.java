package com.naeilmarket.rocket.dashboard.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.PriceSurvey;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.PriceRatingCounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * ROC-317 가격 평가 분포(FR-039, ADR 2026-11-12-price-survey) 계산: 답별 비율 반올림, 응답 없음, 소표본 경계. SQL 없이 이미 센 값으로만
 * 본다. DB까지 거친 응답은 {@code ProductPriceSurveyApiTests}가 본다.
 */
class PriceSurveyRuleTests {

	private final PriceSurveyRule rule = new PriceSurveyRule(30);

	@Test
	@DisplayName("ROC-317: 비싸다 3·적절 5·싸다 2이면 응답 수 10, 비율 0.3·0.5·0.2다(끝의 0은 지운다)")
	void countsAndRates() {
		PriceSurvey survey = this.rule.survey(new PriceRatingCounts(3, 5, 2));

		assertThat(survey.responses()).isEqualTo(10);
		assertThat(survey.expensiveCount()).isEqualTo(3);
		assertThat(survey.fairCount()).isEqualTo(5);
		assertThat(survey.cheapCount()).isEqualTo(2);
		assertThat(survey.expensiveRate().toString()).isEqualTo("0.3");
		assertThat(survey.fairRate().toString()).isEqualTo("0.5");
		assertThat(survey.cheapRate().toString()).isEqualTo("0.2");
	}

	@ParameterizedTest(name = "[{index}] {0}·{1}·{2} → {3}·{4}·{5}")
	@CsvSource({ "1, 1, 1, 0.333, 0.333, 0.333", "2, 1, 0, 0.667, 0.333, 0", "1, 15, 0, 0.063, 0.938, 0",
			"1, 7, 0, 0.125, 0.875, 0", "0, 0, 4, 0, 0, 1" })
	@DisplayName("ROC-317: 비율은 답별 수 ÷ 응답 수를 소수 셋째 자리에서 HALF_UP으로 한 번 반올림한 0~1 값이다(0.0625 → 0.063, 0.9375 → 0.938)")
	void ratesRoundHalfUp(long expensive, long fair, long cheap, String expensiveRate, String fairRate,
			String cheapRate) {
		PriceSurvey survey = this.rule.survey(new PriceRatingCounts(expensive, fair, cheap));

		assertThat(survey.expensiveRate().toString()).isEqualTo(expensiveRate);
		assertThat(survey.fairRate().toString()).isEqualTo(fairRate);
		assertThat(survey.cheapRate().toString()).isEqualTo(cheapRate);
	}

	@Test
	@DisplayName("ROC-317: 응답이 없으면 수는 모두 0, 비율은 모두 null(0으로 채우지 않는다), smallSample은 true다")
	void noResponses() {
		PriceSurvey survey = this.rule.survey(PriceRatingCounts.NONE);

		assertThat(survey).isEqualTo(new PriceSurvey(0, 0, 0, 0, null, null, null, true));
	}

	@ParameterizedTest(name = "[{index}] 기준 30건, 응답 {0}건 → {1}")
	@CsvSource({ "0, true", "1, true", "29, true", "30, false", "31, false", "100, false" })
	@DisplayName("ROC-317: 기준 30건이면 응답 수가 30건 미만만 소표본이다. 정확히 30건은 소표본이 아니다")
	void defaultThresholdBoundary(long responses, boolean expected) {
		PriceSurvey survey = this.rule.survey(new PriceRatingCounts(responses, 0, 0));

		assertThat(survey.responses()).isEqualTo(responses);
		assertThat(survey.smallSample()).isEqualTo(expected);
	}

	@Test
	@DisplayName("ROC-317: 소표본은 답 하나의 수가 아니라 세 수의 합(응답 수)으로 판단한다")
	void usesTotalResponses() {
		assertThat(this.rule.survey(new PriceRatingCounts(10, 10, 9)).smallSample()).isTrue();
		assertThat(this.rule.survey(new PriceRatingCounts(10, 10, 10)).smallSample()).isFalse();
		assertThat(this.rule.survey(new PriceRatingCounts(30, 0, 0)).smallSample()).isFalse();
	}

	@ParameterizedTest(name = "[{index}] 기준 10건, 응답 {0}건 → {1}")
	@CsvSource({ "9, true", "10, false", "29, false" })
	@DisplayName("ROC-317: 기준값을 바꾸면 그 값 미만만 소표본이다")
	void customThreshold(long responses, boolean expected) {
		PriceSurveyRule custom = new PriceSurveyRule(10);

		assertThat(custom.survey(new PriceRatingCounts(responses, 0, 0)).smallSample()).isEqualTo(expected);
	}

	@Test
	@DisplayName("ROC-317: 기준 1건이면 응답이 없을 때만 소표본이다")
	void thresholdOfOne() {
		PriceSurveyRule one = new PriceSurveyRule(1);

		assertThat(one.survey(PriceRatingCounts.NONE).smallSample()).isTrue();
		assertThat(one.survey(new PriceRatingCounts(0, 1, 0)).smallSample()).isFalse();
	}

	@ParameterizedTest(name = "[{index}] {0}")
	@ValueSource(ints = { 0, -1 })
	@DisplayName("ROC-317: 기준값이 1보다 작으면 만들 수 없다(응답 0건이 소표본이 아니게 되므로 기동하지 않는다)")
	void rejectsThresholdBelowOne(int threshold) {
		assertThatIllegalArgumentException().isThrownBy(() -> new PriceSurveyRule(threshold));
	}

}
