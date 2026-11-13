package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-138 판정 문구의 퍼센트 표기(ADR 2026-11-03-dashboard-judgements). 응답의 반올림한 0~1 값 × 100을 소수 첫째 자리로 쓴다. 반올림 전 값이
 * 들어와도 예외 없이 HALF_UP 한 번으로 쓴다.
 */
class JudgementLabelsTests {

	@ParameterizedTest(name = "[{index}] {0} → {1}")
	@CsvSource({ "0.181, 18.1", "0.25, 25.0", "0, 0.0", "1, 100.0", "1.5, 150.0", "0.1815, 18.2", "0.18149, 18.1",
			"0.33441302, 33.4" })
	@DisplayName("ROC-138: 퍼센트는 0~1 값 × 100의 소수 첫째 자리다. 소수 넷째 자리 이하가 있어도 예외 없이 HALF_UP이다")
	void percent(String ratio, String expected) {
		assertThat(JudgementLabels.percent(new BigDecimal(ratio))).isEqualTo(expected);
	}

}
