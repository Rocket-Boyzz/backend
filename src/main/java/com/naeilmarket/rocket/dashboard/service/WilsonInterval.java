package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;

/**
 * 전환율의 윌슨 95% 구간(공통 ADR-029 제안, ADR 2026-11-03-dashboard-judgements). 서버만 계산한다(AI에 맡기지 않는다).
 *
 * <p>
 * p = x ÷ n, z = 1.96일 때 중심 = (p + z²/2n) ÷ (1 + z²/n), 반폭 = z·√(p(1−p)/n + z²/4n²) ÷ (1 + z²/n). 하한 = 중심 − 반폭, 상한 =
 * 중심 + 반폭이고 [0, 1]로 자른다.
 *
 * <ul>
 * <li>n = 고유 조회자, x = 구매자(상품 전체·고객군은 고유 구매자, 추이 칸은 전환한 조회자). n = 0이면 구간이 없다({@code null}).</li>
 * <li><b>임시 규칙</b>: x &gt; n이면 x를 n으로 잘라 계산한다. 상품 전체·고객군의 고유 구매자에는 기간 안에 조회하지 않은 구매자도 들어가 전환율이 1을
 * 넘을 수 있는데(지표 정의 초안 2절), 비율이 1을 넘으면 윌슨 식이 성립하지 않기 때문이다. 이때 구간은 [x = n일 때의 하한, 1]이다.</li>
 * <li>{@link #lower()}·{@link #upper()}는 반올림 전 값이다. 판정 비교(핵심 타깃 하한, 추이 첫 주·마지막 주)는 이 값으로 하고, 응답에는
 * {@link #roundedLower()}·{@link #roundedUpper()}({@link ConversionRate}와 같은 반올림)를 낸다.</li>
 * </ul>
 * @param lower 반올림 전 하한(0~1)
 * @param upper 반올림 전 상한(0~1)
 */
public record WilsonInterval(double lower, double upper) {

	/** 95% 구간의 z 값. 신뢰 수준을 바꾸는 설정은 두지 않는다(ADR-029가 95%로 정함). */
	static final double Z = 1.96;

	/**
	 * @param successes 구매자 수. 시행보다 많으면 시행 수로 자른다(임시 규칙)
	 * @param trials 고유 조회자 수
	 * @return 구간. 시행이 0이면 {@code null}
	 */
	public static WilsonInterval of(long successes, long trials) {
		if (trials <= 0) {
			return null;
		}
		double n = trials;
		double p = Math.min(Math.max(successes, 0), trials) / n;
		double zSquared = Z * Z;
		double denominator = 1 + zSquared / n;
		double center = (p + zSquared / (2 * n)) / denominator;
		double halfWidth = Z * Math.sqrt(p * (1 - p) / n + zSquared / (4 * n * n)) / denominator;
		return new WilsonInterval(Math.max(0, center - halfWidth), Math.min(1, center + halfWidth));
	}

	/** 응답 하한(0~1, 소수 셋째 자리 HALF_UP 한 번, 끝의 0 제거). */
	public BigDecimal roundedLower() {
		return ConversionRate.rounded(this.lower);
	}

	/** 응답 상한(0~1, 소수 셋째 자리 HALF_UP 한 번, 끝의 0 제거). */
	public BigDecimal roundedUpper() {
		return ConversionRate.rounded(this.upper);
	}

}
