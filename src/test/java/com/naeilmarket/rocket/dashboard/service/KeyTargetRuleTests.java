package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * ROC-138 핵심 타깃 후보(공통 ADR-029 제안): (a) 고객군 고유 조회자가 소표본 기준(30명) 이상 (b) 고객군 전환율 ÷ 전체 전환율 ≥ 설정
 * {@code rocket.dashboard.key-target-lift}(1.2) (c) 고객군 윌슨 95% 하한 &gt; 전체 전환율. 비교는 반올림 전 값으로 한다.
 */
class KeyTargetRuleTests {

	private final KeyTargetRule rule = new KeyTargetRule(new SmallSampleRule(30), new BigDecimal("1.2"));

	@Test
	@DisplayName("ROC-138: 고객군 조회자 29명은 전환율이 높아도 후보가 아니고, 30명이면 후보다")
	void viewerBoundary() {
		assertThat(this.rule.isCandidate(29, 29, 100, 20)).isFalse();
		assertThat(this.rule.isCandidate(30, 30, 100, 20)).isTrue();
	}

	@Test
	@DisplayName("ROC-138: 상대 반응이 정확히 1.2배면 후보이고, 1.2배 직전이면 후보가 아니다(반올림 전 값으로 비교)")
	void liftBoundary() {
		// 전체 300/1000 = 0.3. 180/500 = 0.36 → 정확히 1.2배, 179/500 = 0.358 → 1.193배. 두 경우 모두 하한은 0.3보다 높다
		assertThat(this.rule.isCandidate(500, 180, 1000, 300)).isTrue();
		assertThat(this.rule.isCandidate(500, 179, 1000, 300)).isFalse();
		assertThat(WilsonInterval.of(179, 500).lower()).isGreaterThan(0.3);
	}

	@Test
	@DisplayName("ROC-138: 윌슨 하한이 전체 전환율과 같으면 후보가 아니다(하한 > 전체 전환율이어야 한다)")
	void lowerBoundMustExceedOverallRate() {
		assertThat(this.rule.isCandidate(30, 30, new WilsonInterval(0.2, 0.9), 100, 20)).isFalse();
		assertThat(this.rule.isCandidate(30, 30, new WilsonInterval(0.2000001, 0.9), 100, 20)).isTrue();
	}

	@Test
	@DisplayName("ROC-138: 상대 반응이 높아도 하한이 전체 전환율 이하이면 후보가 아니다")
	void highLiftButLowLowerBound() {
		// 전체 20/100 = 0.2, 고객군 9/30 = 0.3(1.5배), 하한 약 0.167
		assertThat(this.rule.isCandidate(30, 9, 100, 20)).isFalse();
	}

	@Test
	@DisplayName("ROC-138: 전체 전환율이 없거나(조회자 0명) 0이면 후보가 없다")
	void noCandidateWithoutOverallRate() {
		assertThat(this.rule.isCandidate(30, 30, 0, 5)).isFalse();
		assertThat(this.rule.isCandidate(30, 30, 100, 0)).isFalse();
	}

	@Test
	@DisplayName("ROC-138: 설정 배수를 쓴다(1.5배면 0.36/0.3 = 1.2배는 후보가 아니다)")
	void liftComesFromSetting() {
		KeyTargetRule strict = new KeyTargetRule(new SmallSampleRule(30), new BigDecimal("1.5"));

		assertThat(strict.isCandidate(500, 180, 1000, 300)).isFalse();
		assertThat(strict.lift()).isEqualByComparingTo("1.5");
	}

	@ParameterizedTest(name = "[{index}] {0}")
	@ValueSource(strings = { "0.99", "0", "-1.2" })
	@DisplayName("ROC-138: 배수가 1보다 작으면 만들 수 없다(기동하지 않는다)")
	void rejectsLiftBelowOne(String lift) {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new KeyTargetRule(new SmallSampleRule(30), new BigDecimal(lift)));
	}

	@Test
	@DisplayName("ROC-138: 배수가 없으면 만들 수 없다")
	void rejectsMissingLift() {
		assertThatIllegalArgumentException().isThrownBy(() -> new KeyTargetRule(new SmallSampleRule(30), null));
	}

}
