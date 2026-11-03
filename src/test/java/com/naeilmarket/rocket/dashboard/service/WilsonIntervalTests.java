package com.naeilmarket.rocket.dashboard.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-138 전환율 윌슨 95% 구간(공통 ADR-029 제안, ADR 2026-11-03-dashboard-judgements). z = 1.96, 경계는 [0, 1], 응답 값은
 * {@link ConversionRate}와 같은 반올림(소수 셋째 자리 HALF_UP 한 번, 끝 0 제거).
 */
class WilsonIntervalTests {

	@ParameterizedTest(name = "[{index}] {0}/{1} → {2}~{3}")
	@CsvSource({ "3, 10, 0.108, 0.603", "60, 200, 0.241, 0.367", "30, 120, 0.181, 0.334", "70, 150, 0.389, 0.546" })
	@DisplayName("ROC-138: 윌슨 95% 구간은 검증값과 같다(반올림한 0~1 값)")
	void matchesVerificationValues(long successes, long trials, String lower, String upper) {
		WilsonInterval interval = WilsonInterval.of(successes, trials);

		assertThat(interval.roundedLower().toString()).isEqualTo(lower);
		assertThat(interval.roundedUpper().toString()).isEqualTo(upper);
	}

	@Test
	@DisplayName("ROC-138: 시행(고유 조회자)이 0이면 구간이 없다(null)")
	void noIntervalWithoutTrials() {
		assertThat(WilsonInterval.of(0, 0)).isNull();
		assertThat(WilsonInterval.of(3, 0)).isNull();
	}

	@Test
	@DisplayName("ROC-138: 성공 0이면 하한은 0이다(0 아래로 내려가지 않는다)")
	void zeroSuccessesHasZeroLower() {
		WilsonInterval interval = WilsonInterval.of(0, 10);

		assertThat(interval.lower()).isGreaterThanOrEqualTo(0);
		assertThat(interval.roundedLower().toString()).isEqualTo("0");
		assertThat(interval.roundedUpper().toString()).isEqualTo("0.278");
	}

	@Test
	@DisplayName("ROC-138: 성공 = 시행이면 상한은 1이다(1 위로 올라가지 않는다)")
	void allSuccessesHasUpperOne() {
		WilsonInterval interval = WilsonInterval.of(10, 10);

		assertThat(interval.upper()).isLessThanOrEqualTo(1);
		assertThat(interval.roundedUpper().toString()).isEqualTo("1");
		assertThat(interval.roundedLower().toString()).isEqualTo("0.722");
	}

	@Test
	@DisplayName("ROC-138: 성공이 시행보다 많으면(조회 없는 구매) 성공을 시행 수로 잘라 계산한다(임시 규칙)")
	void clampsSuccessesToTrials() {
		assertThat(WilsonInterval.of(12, 10)).isEqualTo(WilsonInterval.of(10, 10));
	}

}
