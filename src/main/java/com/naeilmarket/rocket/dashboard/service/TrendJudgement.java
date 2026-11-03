package com.naeilmarket.rocket.dashboard.service;

import java.util.List;

import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.TrendPoint;

/**
 * 기간 추이 판정(공통 ADR-029 제안, ADR 2026-11-03-dashboard-judgements). 주 칸 추이의 첫 주와 마지막 주의 전환율 윌슨 95% 구간을 비교한다.
 *
 * <ul>
 * <li>요청 {@code unit}과 관계없이 늘 주 칸(월요일 시작, Asia/Seoul)으로 판정한다(사용자 결정 2026-11-03). 칸은 {@link TrendCells}가 만든 것을
 * 그대로 받는다: 기간 경계에 일부만 걸친 주와 끝나지 않은 주도 그대로 쓴다(지표 정의 초안 3.4절 "모든 칸을 그대로 쓴다").</li>
 * <li>주의: 끝나지 않은 마지막 주는 7일 전환 귀속이 덜 차서 전환율이 낮게 잡혀 "하락"이 나올 수 있다(ADR에 적음).</li>
 * <li>순서: 주 칸 1개 이하 → 비교 불가, 첫 주·마지막 주 중 하나라도 소표본 → 판정 보류, 첫 주 상한 &lt; 마지막 주 하한 → 상승, 첫 주 하한 &gt; 마지막
 * 주 상한 → 하락, 그 밖(구간이 겹침) → 변화 판정 없음. 비교는 반올림 전 구간 값으로 한다.</li>
 * <li>칸의 x는 전환한 조회자({@code uniqueBuyers}), n은 칸의 고유 조회자다.</li>
 * </ul>
 * 데이터 없음이면 판정 보류로 두는 규칙은 부르는 쪽({@link ProposedMetricsBuilder})이 정한다.
 */
final class TrendJudgement {

	private TrendJudgement() {
	}

	/**
	 * @param weekCells 주 칸 추이(날짜 오름차순)
	 */
	static Result judge(List<TrendPoint> weekCells, SmallSampleRule smallSample) {
		if (weekCells.size() <= 1) {
			return new Result(Code.NOT_COMPARABLE, null, null, null, null);
		}
		TrendPoint first = weekCells.getFirst();
		TrendPoint last = weekCells.getLast();
		if (smallSample.isSmallSample(first.uniqueViewers()) || smallSample.isSmallSample(last.uniqueViewers())) {
			return new Result(Code.INSUFFICIENT, first, last, null, null);
		}
		// 소표본이 아니면 고유 조회자가 1명 이상이라(기준값 1 이상) 구간이 있다
		WilsonInterval firstInterval = WilsonInterval.of(first.uniqueBuyers(), first.uniqueViewers());
		WilsonInterval lastInterval = WilsonInterval.of(last.uniqueBuyers(), last.uniqueViewers());
		return new Result(compare(firstInterval, lastInterval), first, last, firstInterval, lastInterval);
	}

	/**
	 * 두 구간 비교(반올림 전 값). 맞닿은 경우(첫 주 상한 = 마지막 주 하한, 또는 첫 주 하한 = 마지막 주 상한)는 겹친 것으로 보고 변화 판정 없음이다. 구간을
	 * 직접 받아 경계를 테스트하려고 따로 둔다.
	 */
	static Code compare(WilsonInterval first, WilsonInterval last) {
		if (first.upper() < last.lower()) {
			return Code.RISING;
		}
		if (first.lower() > last.upper()) {
			return Code.FALLING;
		}
		return Code.FLAT;
	}

	/** 판정 코드. 응답 {@code judgement.code}·{@code tone}이다. 문구는 {@link JudgementLabels}(임시)에 있다. */
	enum Code {

		RISING("rising", JudgementTone.POSITIVE), FALLING("falling", JudgementTone.CAUTION),
		FLAT("flat", JudgementTone.NEUTRAL), INSUFFICIENT("insufficient", JudgementTone.NEUTRAL),
		NOT_COMPARABLE("not_comparable", JudgementTone.NEUTRAL);

		private final String code;

		private final JudgementTone tone;

		Code(String code, JudgementTone tone) {
			this.code = code;
			this.tone = tone;
		}

		String code() {
			return this.code;
		}

		JudgementTone tone() {
			return this.tone;
		}

	}

	/**
	 * 판정 결과. 판정 카드 문장에 쓰려고 비교한 칸과 구간을 함께 둔다.
	 * @param first 첫 주 칸. 비교 불가면 {@code null}
	 * @param last 마지막 주 칸. 비교 불가면 {@code null}
	 * @param firstInterval 첫 주 구간. 상승·하락·변화 없음일 때만 있다
	 * @param lastInterval 마지막 주 구간. 상승·하락·변화 없음일 때만 있다
	 */
	record Result(Code code, TrendPoint first, TrendPoint last, WilsonInterval firstInterval,
			WilsonInterval lastInterval) {
	}

}
