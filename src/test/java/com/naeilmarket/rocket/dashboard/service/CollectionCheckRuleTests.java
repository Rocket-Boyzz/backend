package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * ROC-138 수집 점검(공통 ADR-029 제안): 조회 없는 구매 비율 = 기간 안 {@code product_view} 없이 구매한 고유 소비자 ÷ 고유 구매자가 설정
 * {@code rocket.dashboard.collection-check-ratio}(0.1)를 <b>넘으면</b> 점검 대상이다. 정확히 10%는 대상이 아니다.
 */
class CollectionCheckRuleTests {

	private final CollectionCheckRule rule = new CollectionCheckRule(new BigDecimal("0.1"));

	@ParameterizedTest(name = "[{index}] 조회 없는 구매자 {0} / 고유 구매자 {1} → {2}")
	@CsvSource({ "0, 5, false", "1, 10, false", "2, 10, true", "10, 100, false", "11, 100, true", "1, 1, true",
			"0, 0, false" })
	@DisplayName("ROC-138: 조회 없는 구매 비율이 10%를 넘을 때만 점검 대상이다(정확히 10%·구매자 0명은 아님)")
	void exceedsBoundary(long buyersWithoutView, long uniqueBuyers, boolean expected) {
		assertThat(this.rule.exceeds(buyersWithoutView, uniqueBuyers)).isEqualTo(expected);
	}

	@Test
	@DisplayName("ROC-138: 로그에 쓰는 비율은 전환율과 같은 반올림이다")
	void ratioIsRounded() {
		assertThat(this.rule.ratio(2, 3).toString()).isEqualTo("0.667");
		assertThat(this.rule.ratio(0, 0)).isNull();
	}

	@ParameterizedTest(name = "[{index}] {0}")
	@ValueSource(strings = { "-0.01", "1.01" })
	@DisplayName("ROC-138: 기준 비율이 0~1 밖이면 만들 수 없다(기동하지 않는다)")
	void rejectsRatioOutOfRange(String ratio) {
		assertThatIllegalArgumentException().isThrownBy(() -> new CollectionCheckRule(new BigDecimal(ratio)));
	}

	@Test
	@DisplayName("ROC-138: 기준 비율이 없으면 만들 수 없다")
	void rejectsMissingRatio() {
		assertThatIllegalArgumentException().isThrownBy(() -> new CollectionCheckRule(null));
	}

}
