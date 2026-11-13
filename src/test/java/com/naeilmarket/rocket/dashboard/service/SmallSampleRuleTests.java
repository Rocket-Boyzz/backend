package com.naeilmarket.rocket.dashboard.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * ROC-137 소표본 판정 규칙: 고유 조회자 &lt; 기준값(지표 정의 초안 ROC-157 5.1절, BR-009, ADR-016). 기준값은 설정이고 1 이상이어야 한다.
 */
class SmallSampleRuleTests {

	@ParameterizedTest(name = "[{index}] 기준 30명, 고유 조회자 {0}명 → {1}")
	@CsvSource({ "0, true", "1, true", "29, true", "30, false", "31, false", "100, false" })
	@DisplayName("ROC-137: 기준 30명이면 30명 미만만 소표본이다. 정확히 30명은 소표본이 아니고, 0명은 소표본이다")
	void defaultThresholdBoundary(long uniqueViewers, boolean expected) {
		assertThat(new SmallSampleRule(30).isSmallSample(uniqueViewers)).isEqualTo(expected);
	}

	@ParameterizedTest(name = "[{index}] 기준 10명, 고유 조회자 {0}명 → {1}")
	@CsvSource({ "9, true", "10, false", "29, false" })
	@DisplayName("ROC-137: 기준값을 바꾸면 그 값 미만만 소표본이다")
	void customThreshold(long uniqueViewers, boolean expected) {
		assertThat(new SmallSampleRule(10).isSmallSample(uniqueViewers)).isEqualTo(expected);
	}

	@Test
	@DisplayName("ROC-137: 기준 1명이면 조회자가 없을 때만 소표본이다")
	void thresholdOfOne() {
		SmallSampleRule rule = new SmallSampleRule(1);

		assertThat(rule.isSmallSample(0)).isTrue();
		assertThat(rule.isSmallSample(1)).isFalse();
	}

	@ParameterizedTest(name = "[{index}] {0}")
	@ValueSource(ints = { 0, -1 })
	@DisplayName("ROC-137: 기준값이 1보다 작으면 만들 수 없다(조회자 0명인 칸·고객군이 소표본이 아니게 되므로 기동하지 않는다)")
	void rejectsThresholdBelowOne(int threshold) {
		assertThatIllegalArgumentException().isThrownBy(() -> new SmallSampleRule(threshold));
	}

}
