package com.naeilmarket.rocket.dashboard.service;

/**
 * 표본 충분도 판정(공통 ADR-029 제안, ADR 2026-11-03-dashboard-judgements): 고유 조회자 30명 미만 판정 보류, 30~99명 예비, 100명 이상 판정
 * 가능. 경계는 소표본과 같이 "미만"이다(정확히 30명은 예비, 정확히 100명은 판정 가능).
 *
 * <ul>
 * <li>30명은 소표본 기준({@link SmallSampleRule}, 설정 {@code rocket.dashboard.small-sample-viewers})을 그대로 쓴다. 두 판정이 어긋나지
 * 않게 하려고 따로 두지 않는다.</li>
 * <li>100명은 설정 {@code rocket.dashboard.judgeable-viewers}다. 30·100명 모두 팀 합의 전 제안값이다.</li>
 * <li>상품 전체({@code core.uniqueViewers}, 고른 기간 기준 ADR-039)에만 쓴다. 추이 칸·고객군 칸은 소표본 여부만 본다.</li>
 * </ul>
 */
public final class SampleStageRule {

	private final SmallSampleRule smallSample;

	private final int judgeableViewers;

	/**
	 * @param judgeableViewers 판정 가능이 되는 최소 고유 조회자 수. 소표본 기준보다 커야 한다(같거나 작으면 예비 단계가 없어지므로 기동하지 않는다)
	 */
	public SampleStageRule(SmallSampleRule smallSample, int judgeableViewers) {
		if (judgeableViewers <= smallSample.minViewers()) {
			throw new IllegalArgumentException("rocket.dashboard.judgeable-viewers는 rocket.dashboard.small-sample-viewers("
					+ smallSample.minViewers() + ")보다 커야 한다: " + judgeableViewers);
		}
		this.smallSample = smallSample;
		this.judgeableViewers = judgeableViewers;
	}

	public SampleStage stage(long uniqueViewers) {
		if (this.smallSample.isSmallSample(uniqueViewers)) {
			return SampleStage.INSUFFICIENT;
		}
		return (uniqueViewers < this.judgeableViewers) ? SampleStage.PRELIMINARY : SampleStage.JUDGEABLE;
	}

	/** 판정 보류 경계(소표본 기준). 문구의 숫자에 쓴다. */
	public int smallSampleViewers() {
		return this.smallSample.minViewers();
	}

	/** 판정 가능 경계. 문구의 숫자에 쓴다. */
	public int judgeableViewers() {
		return this.judgeableViewers;
	}

}
