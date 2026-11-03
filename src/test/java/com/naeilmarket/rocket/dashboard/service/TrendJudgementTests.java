package com.naeilmarket.rocket.dashboard.service;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.TrendPoint;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-138 기간 추이 판정(공통 ADR-029 제안): 주 칸의 첫 주와 마지막 주의 전환율 윌슨 95% 구간을 비교한다. 순서는 주 칸 1개 이하 → 비교 불가,
 * 둘 중 하나라도 소표본 → 판정 보류, 첫 주 상한 &lt; 마지막 주 하한 → 상승, 첫 주 하한 &gt; 마지막 주 상한 → 하락, 그 밖 → 변화 판정 없음.
 */
class TrendJudgementTests {

	private static final SmallSampleRule SMALL_SAMPLE = new SmallSampleRule(30);

	private static final LocalDate OCT_19 = LocalDate.of(2026, 10, 19);

	private static final LocalDate OCT_26 = LocalDate.of(2026, 10, 26);

	private static final LocalDate NOV_2 = LocalDate.of(2026, 11, 2);

	@Test
	@DisplayName("ROC-138: 주 칸이 0개·1개면 not_comparable(비교 불가)이다")
	void notComparableWithOneWeekOrLess() {
		assertThat(TrendJudgement.judge(List.of(), SMALL_SAMPLE).code()).isEqualTo(TrendJudgement.Code.NOT_COMPARABLE);
		assertThat(TrendJudgement.judge(List.of(week(OCT_19, 7, 120, 30)), SMALL_SAMPLE).code())
			.isEqualTo(TrendJudgement.Code.NOT_COMPARABLE);
	}

	@Test
	@DisplayName("ROC-138: 첫 주나 마지막 주의 고유 조회자가 30명 미만이면 insufficient(판정 보류)다")
	void insufficientWhenEitherWeekIsSmall() {
		assertThat(TrendJudgement.judge(List.of(week(OCT_19, 7, 29, 1), week(OCT_26, 7, 150, 70)), SMALL_SAMPLE)
			.code()).isEqualTo(TrendJudgement.Code.INSUFFICIENT);
		assertThat(TrendJudgement.judge(List.of(week(OCT_19, 7, 120, 30), week(OCT_26, 7, 29, 29)), SMALL_SAMPLE)
			.code()).isEqualTo(TrendJudgement.Code.INSUFFICIENT);
	}

	@Test
	@DisplayName("ROC-138: 첫 주 상한 < 마지막 주 하한이면 rising(상승)이다. 가운데 주는 보지 않는다")
	void rising() {
		TrendJudgement.Result result = TrendJudgement.judge(
				List.of(week(OCT_19, 4, 120, 30), week(OCT_26, 7, 10, 0), week(NOV_2, 3, 150, 70)), SMALL_SAMPLE);

		assertThat(result.code()).isEqualTo(TrendJudgement.Code.RISING);
		assertThat(result.first().period()).isEqualTo(OCT_19);
		assertThat(result.last().period()).isEqualTo(NOV_2);
		assertThat(result.firstInterval().roundedUpper().toString()).isEqualTo("0.334");
		assertThat(result.lastInterval().roundedLower().toString()).isEqualTo("0.389");
	}

	@Test
	@DisplayName("ROC-138: 첫 주 하한 > 마지막 주 상한이면 falling(하락)이다")
	void falling() {
		assertThat(TrendJudgement.judge(List.of(week(OCT_19, 7, 150, 70), week(OCT_26, 7, 120, 30)), SMALL_SAMPLE)
			.code()).isEqualTo(TrendJudgement.Code.FALLING);
	}

	@Test
	@DisplayName("ROC-138: 두 구간이 겹치면 flat(변화 판정 없음)이다")
	void flatWhenIntervalsOverlap() {
		assertThat(TrendJudgement.judge(List.of(week(OCT_19, 7, 120, 30), week(OCT_26, 7, 150, 40)), SMALL_SAMPLE)
			.code()).isEqualTo(TrendJudgement.Code.FLAT);
	}

	@Test
	@DisplayName("ROC-138: 소표본인 주 칸 1개만 있으면 판정 보류보다 비교 불가가 먼저다")
	void notComparableBeforeInsufficient() {
		assertThat(TrendJudgement.judge(List.of(week(OCT_19, 7, 5, 1)), SMALL_SAMPLE).code())
			.isEqualTo(TrendJudgement.Code.NOT_COMPARABLE);
	}

	@Test
	@DisplayName("ROC-138: 첫 주·마지막 주 고유 조회자가 정확히 30명이면 소표본이 아니라 구간을 비교한다")
	void thirtyViewersAreCompared() {
		TrendJudgement.Result result = TrendJudgement
			.judge(List.of(week(OCT_19, 7, 30, 5), week(OCT_26, 7, 30, 6)), SMALL_SAMPLE);

		assertThat(result.code()).isEqualTo(TrendJudgement.Code.FLAT);
		assertThat(result.firstInterval()).isNotNull();
		assertThat(result.lastInterval()).isNotNull();
	}

	@Test
	@DisplayName("ROC-138: 첫 주 상한 = 마지막 주 하한(또는 첫 주 하한 = 마지막 주 상한)으로 맞닿으면 겹친 것으로 보고 flat이다")
	void touchingIntervalsAreFlat() {
		assertThat(TrendJudgement.compare(new WilsonInterval(0.1, 0.3), new WilsonInterval(0.3, 0.5)))
			.isEqualTo(TrendJudgement.Code.FLAT);
		assertThat(TrendJudgement.compare(new WilsonInterval(0.3, 0.5), new WilsonInterval(0.1, 0.3)))
			.isEqualTo(TrendJudgement.Code.FLAT);
		// 조금이라도 떨어지면 상승·하락이다
		assertThat(TrendJudgement.compare(new WilsonInterval(0.1, 0.2999999), new WilsonInterval(0.3, 0.5)))
			.isEqualTo(TrendJudgement.Code.RISING);
		assertThat(TrendJudgement.compare(new WilsonInterval(0.3000001, 0.5), new WilsonInterval(0.1, 0.3)))
			.isEqualTo(TrendJudgement.Code.FALLING);
	}

	@Test
	@DisplayName("ROC-138: 판정마다 code·tone이 정해져 있다")
	void codesAndTones() {
		assertThat(TrendJudgement.Code.RISING.code()).isEqualTo("rising");
		assertThat(TrendJudgement.Code.RISING.tone()).isEqualTo(JudgementTone.POSITIVE);
		assertThat(TrendJudgement.Code.FALLING.code()).isEqualTo("falling");
		assertThat(TrendJudgement.Code.FALLING.tone()).isEqualTo(JudgementTone.CAUTION);
		assertThat(TrendJudgement.Code.FLAT.code()).isEqualTo("flat");
		assertThat(TrendJudgement.Code.FLAT.tone()).isEqualTo(JudgementTone.NEUTRAL);
		assertThat(TrendJudgement.Code.INSUFFICIENT.code()).isEqualTo("insufficient");
		assertThat(TrendJudgement.Code.INSUFFICIENT.tone()).isEqualTo(JudgementTone.NEUTRAL);
		assertThat(TrendJudgement.Code.NOT_COMPARABLE.code()).isEqualTo("not_comparable");
		assertThat(TrendJudgement.Code.NOT_COMPARABLE.tone()).isEqualTo(JudgementTone.NEUTRAL);
	}

	/** 주 칸. 고유 조회자 viewers명 중 converted명이 전환했다. */
	static TrendPoint week(LocalDate monday, int days, long viewers, long converted) {
		return new TrendPoint(monday, days, viewers, converted, viewers, converted,
				ConversionRate.of(converted, viewers), SMALL_SAMPLE.isSmallSample(viewers));
	}

}
