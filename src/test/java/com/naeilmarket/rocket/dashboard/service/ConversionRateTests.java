package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-134 가상 구매 전환율 = 고유 구매자 ÷ 고유 조회자(ADR-016, 지표 정의 초안 2·6절). 0~1 비율, 소수 셋째 자리 HALF_UP, 반올림은 한 번.
 */
class ConversionRateTests {

	@ParameterizedTest(name = "[{index}] {0}/{1} = {2}")
	@CsvSource({ "2, 3, 0.667", "1, 8, 0.125", "1, 6, 0.167", "15, 100, 0.15", "1, 16, 0.063", "3, 16, 0.188",
			"0, 5, 0", "1, 1, 1", "39, 200, 0.195", "1, 22, 0.045" })
	@DisplayName("ROC-134: 고유 구매자 ÷ 고유 조회자를 소수 셋째 자리에서 HALF_UP으로 반올림하고 끝의 0은 지운다")
	void roundsHalfUpToThreeDecimals(long buyers, long viewers, String expected) {
		BigDecimal rate = ConversionRate.of(buyers, viewers);

		assertThat(rate).isEqualByComparingTo(expected);
		assertThat(rate.toString()).isEqualTo(expected);
	}

	@Test
	@DisplayName("ROC-134: 1/16 = 0.0625는 HALF_EVEN(0.062)이 아니라 HALF_UP으로 0.063이다")
	void halfUpNotHalfEven() {
		assertThat(ConversionRate.of(1, 16)).isEqualByComparingTo("0.063");
	}

	@Test
	@DisplayName("ROC-134: 고유 조회자가 0이면 null이다(구매자가 있어도). 0으로 채우지 않는다")
	void nullWhenNoViewers() {
		assertThat(ConversionRate.of(0, 0)).isNull();
		assertThat(ConversionRate.of(1, 0)).isNull();
	}

	@ParameterizedTest(name = "[{index}] {0} → {1}")
	@CsvSource({ "0.10779, 0.108", "0.3344130, 0.334", "0.0625, 0.063", "0.9999999, 1", "0.0, 0", "1.5, 1.5" })
	@DisplayName("ROC-138: 반올림 전 비율(윌슨 구간·노출 대비 조회율)도 전환율과 같이 소수 셋째 자리 HALF_UP 한 번, 끝의 0 제거다")
	void roundsComputedRatioLikeConversionRate(double ratio, String expected) {
		assertThat(ConversionRate.rounded(ratio).toString()).isEqualTo(expected);
	}

	@Test
	@DisplayName("ROC-134: 1을 넘는 값(조회 범위 밖에서 조회한 구매자)도 지수 표기 없이 정수·소수로 돌려준다")
	void aboveOneHasPlainScale() {
		assertThat(ConversionRate.of(10, 1).toString()).isEqualTo("10");
		assertThat(ConversionRate.of(3, 2).toString()).isEqualTo("1.5");
	}

}
