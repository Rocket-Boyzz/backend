package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;

/**
 * 카테고리 대비 판정(공통 ADR-029·049 제안, ADR 2026-11-04-dashboard-category-baseline). 이 상품의 전환율을 같은 세부 카테고리 기존 상품 평균과만 비교한다. 테스트
 * 상품 평균은 보여 주기만 하고 판정하지 않는다.
 *
 * <ul>
 * <li>상품 전환율 윌슨 95% 구간 하한 &gt; 기존 평균 → {@link Code#HIGHER}, 상한 &lt; 기존 평균 → {@link Code#LOWER}, 그 밖(구간이 평균을 포함하거나 경계가 정확히
 * 같음) → {@link Code#SIMILAR}.</li>
 * <li>이 상품의 고유 조회자가 소표본({@link SmallSampleRule})이거나 기존 평균의 고유 조회자 합이 소표본이거나 0명이면 {@link Code#INSUFFICIENT}다.</li>
 * <li>비교는 <b>반올림 전 값</b>으로 한다: 구간은 {@link WilsonInterval#lower()}·{@link WilsonInterval#upper()}, 기존 평균은 고유 수의 나눗셈 그대로다.
 * 구간은 구매자를 조회자 수로 잘라 계산한다({@link WilsonInterval}).</li>
 * </ul>
 * 서버만 판정한다(AI에 맡기지 않는다, CLAUDE.md).
 */
public final class CategoryBaselineRule {

	/** 판정 코드와 표시 톤. */
	public enum Code {

		HIGHER("higher", JudgementTone.POSITIVE), LOWER("lower", JudgementTone.CAUTION),
		SIMILAR("similar", JudgementTone.NEUTRAL), INSUFFICIENT("insufficient", JudgementTone.NEUTRAL);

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

	private final SmallSampleRule smallSample;

	public CategoryBaselineRule(SmallSampleRule smallSample) {
		this.smallSample = smallSample;
	}

	/**
	 * @param productViewers 이 상품 고유 조회자({@code core.uniqueViewers})
	 * @param productBuyers 이 상품 고유 구매자({@code core.uniqueBuyers})
	 * @param baselineViewers 기존 상품의 상품별 고유 조회자 합
	 * @param baselineBuyers 기존 상품의 상품별 고유 구매자 합
	 */
	public Code judge(long productViewers, long productBuyers, long baselineViewers, long baselineBuyers) {
		return judge(productViewers, WilsonInterval.of(productBuyers, productViewers), baselineViewers,
				baselineBuyers);
	}

	/** 구간을 받아 판정한다. 하한·상한이 정확히 기존 평균인 경계를 테스트하려고 둔다. */
	Code judge(long productViewers, WilsonInterval interval, long baselineViewers, long baselineBuyers) {
		if (interval == null || this.smallSample.isSmallSample(productViewers)
				|| this.smallSample.isSmallSample(baselineViewers)) {
			return Code.INSUFFICIENT;
		}
		double average = (double) baselineBuyers / baselineViewers;
		if (interval.lower() > average) {
			return Code.HIGHER;
		}
		if (interval.upper() < average) {
			return Code.LOWER;
		}
		return Code.SIMILAR;
	}

	/**
	 * 이 상품 전환율 ÷ 기존 평균. 정확한 분수 (상품 구매자 × 기존 조회자) ÷ (상품 조회자 × 기존 구매자)를 소수 둘째 자리 HALF_UP 한 번만 반올림한다(끝 0 제거).
	 * 반올림한 전환율로 다시 나누지 않는다.
	 * @return 이 상품 조회자가 0명이거나 기존 조회자·구매자가 0명이면(기존 평균이 없거나 0) {@code null}
	 */
	public static BigDecimal ratio(long productBuyers, long productViewers, long baselineBuyers,
			long baselineViewers) {
		if (productViewers <= 0 || baselineViewers <= 0 || baselineBuyers <= 0) {
			return null;
		}
		return ConversionRate.times(BigDecimal.valueOf(productBuyers).multiply(BigDecimal.valueOf(baselineViewers)),
				BigDecimal.valueOf(productViewers).multiply(BigDecimal.valueOf(baselineBuyers)));
	}

	/** 소표본 기준. 문구의 숫자("30명 미만")에 쓴다. */
	public int minViewers() {
		return this.smallSample.minViewers();
	}

}
