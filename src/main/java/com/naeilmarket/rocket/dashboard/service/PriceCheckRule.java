package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;

/**
 * 가격 검토 방향 판정(공통 ADR-029 제안, ADR 2026-11-04-dashboard-category-baseline). 카테고리 대비 반응이 낮고({@link CategoryBaselineRule.Code#LOWER}) 카테고리 중앙값 대비
 * 가격 차이({@code pricePosition.diffRate})가 설정 {@code rocket.dashboard.price-check-diff-rate}(기본 0.15) 이상이면 "가격 먼저 점검"이다. 가격 평가("비싸다"
 * 응답 비율, FR-039)는 쓰지 않는다.
 *
 * <ul>
 * <li>카테고리 판정이 보류이거나 가격 위치가 없으면 {@link Code#INSUFFICIENT}다.</li>
 * <li>비교는 반올림 전 값으로 한다({@link PriceReading#diffRateAtLeast}). 응답 diffRate가 0.15로 반올림돼도 정확한 값이 15% 미만이면 점검이 아니다.</li>
 * <li>기준값 0.15는 제안값이라 설정이고, 0 미만이면 기동하지 않는다(0은 허용: 중앙값과 같거나 비싼 상품이 모두 점검 대상이 된다).</li>
 * </ul>
 */
public final class PriceCheckRule {

	/** 판정 코드와 표시 톤. */
	public enum Code {

		CHECK_PRICE("check_price", JudgementTone.CAUTION), NO_SIGNAL("no_signal", JudgementTone.NEUTRAL),
		INSUFFICIENT("insufficient", JudgementTone.NEUTRAL);

		private final String code;

		private final JudgementTone tone;

		Code(String code, JudgementTone tone) {
			this.code = code;
			this.tone = tone;
		}

		public String code() {
			return this.code;
		}

		public JudgementTone tone() {
			return this.tone;
		}

	}

	private final BigDecimal minDiffRate;

	/**
	 * @param minDiffRate 가격 차이 점검 기준(0~1 비율, 0.15 = +15%). 없거나 0 미만이면 기동하지 않는다
	 */
	public PriceCheckRule(BigDecimal minDiffRate) {
		if (minDiffRate == null || minDiffRate.signum() < 0) {
			throw new IllegalArgumentException(
					"rocket.dashboard.price-check-diff-rate는 0 이상이어야 한다: " + minDiffRate);
		}
		this.minDiffRate = minDiffRate;
	}

	/**
	 * @param category 카테고리 대비 판정
	 * @param reading 가격 위치와 정확한 분수. 가격 위치를 낼 수 없으면 {@code null}
	 */
	public Code check(CategoryBaselineRule.Code category, PriceReading reading) {
		if (category == CategoryBaselineRule.Code.INSUFFICIENT || reading == null) {
			return Code.INSUFFICIENT;
		}
		if (category == CategoryBaselineRule.Code.LOWER && reading.diffRateAtLeast(this.minDiffRate)) {
			return Code.CHECK_PRICE;
		}
		return Code.NO_SIGNAL;
	}

	/** 점검 기준 비율. 문구의 숫자("15%")에 쓴다. */
	public BigDecimal minDiffRate() {
		return this.minDiffRate;
	}

}
