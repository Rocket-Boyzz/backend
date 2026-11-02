package com.naeilmarket.rocket.dashboard.service;

import java.time.Clock;
import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * ROC-135 추이 전환 기간 설정({@code rocket.dashboard.trend-conversion-window})은 0보다 커야 한다. 0 이하면 기동하지 않는다.
 */
class ProductMetricsServiceTests {

	@ParameterizedTest(name = "[{index}] {0}")
	@ValueSource(strings = { "PT0S", "-PT1H" })
	@DisplayName("ROC-135: 전환 기간이 0 이하면 서비스를 만들 수 없다")
	void rejectsNonPositiveConversionWindow(String window) {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new ProductMetricsService(null, null, Clock.systemUTC(), Duration.parse(window)));
	}

}
