package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;

/**
 * 핵심 타깃 후보 판정(공통 ADR-029 제안, ADR 2026-11-03-dashboard-judgements). 고객군 칸 하나가 아래 셋을 모두 채우면 후보다.
 * <ol>
 * <li>고객군 고유 조회자가 소표본이 아니다({@link SmallSampleRule}, 30명 이상).</li>
 * <li>상대 반응 = 고객군 전환율 ÷ 전체 전환율 ≥ 설정 {@code rocket.dashboard.key-target-lift}(1.2배).</li>
 * <li>고객군 전환율 윌슨 95% 하한 &gt; 전체 전환율.</li>
 * </ol>
 * 전체 전환율이 없거나(고유 조회자 0명) 0이면 후보가 없다(상대 반응을 정할 수 없다).
 *
 * <p>
 * 비교는 모두 <b>반올림 전 값</b>으로 한다. 상대 반응은 고유 수 그대로 곱해 비교해(고객군 구매자 × 전체 조회자 ≥ 배수 × 고객군 조회자 × 전체 구매자)
 * 정확히 1.2배인 경계에서 부동소수 오차가 나지 않게 한다. 전환율이 1을 넘는 경우(조회 없는 구매)도 고유 수 그대로 쓴다. 윌슨 구간만 구매자를 조회자 수로
 * 자른다({@link WilsonInterval}).
 */
public final class KeyTargetRule {

	private final SmallSampleRule smallSample;

	private final BigDecimal lift;

	/**
	 * @param lift 상대 반응 최소 배수. 1 이상이어야 한다(1 미만이면 전체보다 반응이 낮은 고객군도 "상대 반응 높음"이 되므로 기동하지 않는다)
	 */
	public KeyTargetRule(SmallSampleRule smallSample, BigDecimal lift) {
		if (lift == null || lift.compareTo(BigDecimal.ONE) < 0) {
			throw new IllegalArgumentException("rocket.dashboard.key-target-lift는 1 이상이어야 한다: " + lift);
		}
		this.smallSample = smallSample;
		this.lift = lift;
	}

	/**
	 * @param viewers 고객군 고유 조회자
	 * @param buyers 고객군 고유 구매자
	 * @param overallViewers 상품 전체 고유 조회자({@code core.uniqueViewers})
	 * @param overallBuyers 상품 전체 고유 구매자({@code core.uniqueBuyers})
	 */
	public boolean isCandidate(long viewers, long buyers, long overallViewers, long overallBuyers) {
		WilsonInterval interval = WilsonInterval.of(buyers, viewers);
		return interval != null && isCandidate(viewers, buyers, interval, overallViewers, overallBuyers);
	}

	/** 구간을 받아 판정한다. 하한 = 전체 전환율인 경계를 테스트하려고 둔다. */
	boolean isCandidate(long viewers, long buyers, WilsonInterval interval, long overallViewers, long overallBuyers) {
		if (overallViewers <= 0 || overallBuyers <= 0 || this.smallSample.isSmallSample(viewers)) {
			return false;
		}
		BigDecimal segmentTimesOverall = BigDecimal.valueOf(buyers).multiply(BigDecimal.valueOf(overallViewers));
		BigDecimal required = this.lift.multiply(BigDecimal.valueOf(viewers))
			.multiply(BigDecimal.valueOf(overallBuyers));
		if (segmentTimesOverall.compareTo(required) < 0) {
			return false;
		}
		return interval.lower() > (double) overallBuyers / overallViewers;
	}

	/** 상대 반응 최소 배수. 문구의 숫자("1.2배")에 쓴다. */
	public BigDecimal lift() {
		return this.lift;
	}

	/** 소표본 기준. 문구의 숫자("조회자 30명 이상")에 쓴다. */
	public int minViewers() {
		return this.smallSample.minViewers();
	}

}
