package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 가상 구매 전환율 = 고유 구매자 ÷ 고유 조회자(ADR-016, 지표 정의 초안 ROC-157 2·6절). 서버만 계산한다(AI에 맡기지 않는다).
 *
 * <ul>
 * <li>0~1 비율. 고유 수로 나눈 원래 값을 소수 셋째 자리에서 HALF_UP(사사오입)으로 <b>한 번만</b> 반올림한다. 반올림한 값으로 다시 계산하지
 * 않는다. 화면은 이 값 × 100을 퍼센트로 보인다(0.195 → 19.5%).</li>
 * <li>끝의 0은 지운다(0.150 → 0.15, 1.000 → 1). 초안 6절의 응답 예와 같은 모양이고, 값은 같다.</li>
 * <li>고유 조회자가 0이면 {@code null}이다. 0으로 채우지 않는다(2.2절).</li>
 * <li>같은 반올림을 다른 값에도 쓴다. {@link #rounded(BigDecimal, BigDecimal)}는 가격 위치 diffRate처럼 음수·1 초과 값에도 쓰인다
 * (HALF_UP은 0에서 먼 쪽으로 올린다).</li>
 * </ul>
 */
public final class ConversionRate {

	/** 소수 셋째 자리까지. */
	static final int SCALE = 3;

	/** 배수는 소수 둘째 자리까지(ai 명세 값 규칙). */
	static final int TIMES_SCALE = 2;

	private ConversionRate() {
	}

	/**
	 * @return 전환율. 고유 조회자가 0이면 {@code null}
	 */
	public static BigDecimal of(long uniqueBuyers, long uniqueViewers) {
		if (uniqueViewers == 0) {
			return null;
		}
		return plain(BigDecimal.valueOf(uniqueBuyers)
			.divide(BigDecimal.valueOf(uniqueViewers), SCALE, RoundingMode.HALF_UP));
	}

	/**
	 * 이미 계산한 비율(반올림 전 값)을 전환율과 같은 모양으로 반올림한다. 윌슨 구간(ROC-138)처럼 나눗셈 하나로 나오지 않는 0~1 값에
	 * 쓴다. {@code double}은 {@link BigDecimal#valueOf(double)}(가장 짧은 10진 표기)로 바꾼 뒤 소수 셋째 자리 HALF_UP 한 번이다.
	 */
	static BigDecimal rounded(double ratio) {
		return plain(BigDecimal.valueOf(ratio).setScale(SCALE, RoundingMode.HALF_UP));
	}

	/**
	 * 정확한 분수 numerator ÷ denominator를 전환율과 같은 모양으로 반올림한다(소수 셋째 자리 HALF_UP 한 번). 가격 위치 diffRate(ROC-138)처럼
	 * 음수일 수 있는 값에 쓴다. HALF_UP은 0에서 먼 쪽으로 올린다(−0.0005 → −0.001).
	 */
	static BigDecimal rounded(BigDecimal numerator, BigDecimal denominator) {
		return plain(numerator.divide(denominator, SCALE, RoundingMode.HALF_UP));
	}

	/**
	 * 정확한 분수 numerator ÷ denominator를 배수로 반올림한다(소수 둘째 자리 HALF_UP 한 번, 끝 0 제거, 지수 표기 없음). 카테고리 비교 {@code ratio}
	 * (이 상품 전환율 ÷ 기존 상품 평균, ROC-199)가 쓴다. 배수의 자릿수는 ai 명세의 값 규칙(배수 소수 둘째 자리, ADR-037 {@code times})과 같다.
	 */
	static BigDecimal times(BigDecimal numerator, BigDecimal denominator) {
		return plain(numerator.divide(denominator, TIMES_SCALE, RoundingMode.HALF_UP));
	}

	/** 끝의 0을 지우고 지수 표기가 나지 않게 한다. 고객군 비교의 차이({@link KeyTargetComparison})도 같은 모양으로 낸다. */
	static BigDecimal plain(BigDecimal rounded) {
		BigDecimal rate = rounded.stripTrailingZeros();
		// 10.000을 지우면 1E+1이 되어 JSON에 지수 표기로 나간다. 정수 자리는 남긴다.
		return (rate.scale() < 0) ? rate.setScale(0) : rate;
	}

}
