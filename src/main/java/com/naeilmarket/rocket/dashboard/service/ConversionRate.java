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
 * </ul>
 */
public final class ConversionRate {

	/** 소수 셋째 자리까지. */
	static final int SCALE = 3;

	private ConversionRate() {
	}

	/**
	 * @return 전환율. 고유 조회자가 0이면 {@code null}
	 */
	public static BigDecimal of(long uniqueBuyers, long uniqueViewers) {
		if (uniqueViewers == 0) {
			return null;
		}
		BigDecimal rate = BigDecimal.valueOf(uniqueBuyers)
			.divide(BigDecimal.valueOf(uniqueViewers), SCALE, RoundingMode.HALF_UP)
			.stripTrailingZeros();
		// 10.000을 지우면 1E+1이 되어 JSON에 지수 표기로 나간다. 정수 자리는 남긴다.
		return (rate.scale() < 0) ? rate.setScale(0) : rate;
	}

}
