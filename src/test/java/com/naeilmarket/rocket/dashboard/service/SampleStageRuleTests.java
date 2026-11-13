package com.naeilmarket.rocket.dashboard.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * ROC-138 표본 충분도 단계(공통 ADR-029 제안): 고유 조회자 30명 미만 판정 보류, 30~99명 예비, 100명 이상 판정 가능. 30은 소표본 기준
 * ({@link SmallSampleRule}), 100은 설정 {@code rocket.dashboard.judgeable-viewers}다.
 */
class SampleStageRuleTests {

	private final SampleStageRule rule = new SampleStageRule(new SmallSampleRule(30), 100);

	@ParameterizedTest(name = "[{index}] 고유 조회자 {0}명 → {1}")
	@CsvSource({ "0, INSUFFICIENT", "29, INSUFFICIENT", "30, PRELIMINARY", "99, PRELIMINARY", "100, JUDGEABLE",
			"101, JUDGEABLE" })
	@DisplayName("ROC-138: 경계 29/30/99/100명에서 판정 보류·예비·판정 가능이 나뉜다")
	void stageBoundary(long uniqueViewers, SampleStage expected) {
		assertThat(this.rule.stage(uniqueViewers)).isEqualTo(expected);
	}

	@Test
	@DisplayName("ROC-138: 단계마다 code·tone이 정해져 있다(insufficient/caution, preliminary/neutral, judgeable/positive)")
	void codesAndTones() {
		assertThat(SampleStage.INSUFFICIENT.code()).isEqualTo("insufficient");
		assertThat(SampleStage.INSUFFICIENT.tone()).isEqualTo(JudgementTone.CAUTION);
		assertThat(SampleStage.PRELIMINARY.code()).isEqualTo("preliminary");
		assertThat(SampleStage.PRELIMINARY.tone()).isEqualTo(JudgementTone.NEUTRAL);
		assertThat(SampleStage.JUDGEABLE.code()).isEqualTo("judgeable");
		assertThat(SampleStage.JUDGEABLE.tone()).isEqualTo(JudgementTone.POSITIVE);
	}

	@Test
	@DisplayName("ROC-138: 기준값을 바꾸면 그 값으로 나뉜다(소표본 10명, 판정 가능 50명)")
	void customThresholds() {
		SampleStageRule custom = new SampleStageRule(new SmallSampleRule(10), 50);

		assertThat(custom.stage(9)).isEqualTo(SampleStage.INSUFFICIENT);
		assertThat(custom.stage(10)).isEqualTo(SampleStage.PRELIMINARY);
		assertThat(custom.stage(49)).isEqualTo(SampleStage.PRELIMINARY);
		assertThat(custom.stage(50)).isEqualTo(SampleStage.JUDGEABLE);
		assertThat(custom.smallSampleViewers()).isEqualTo(10);
		assertThat(custom.judgeableViewers()).isEqualTo(50);
	}

	@ParameterizedTest(name = "[{index}] 판정 가능 기준 {0}명")
	@ValueSource(ints = { 30, 29, 0 })
	@DisplayName("ROC-138: 판정 가능 기준이 소표본 기준(30명)보다 크지 않으면 만들 수 없다(기동하지 않는다)")
	void rejectsJudgeableNotAboveSmallSample(int judgeableViewers) {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new SampleStageRule(new SmallSampleRule(30), judgeableViewers));
	}

}
