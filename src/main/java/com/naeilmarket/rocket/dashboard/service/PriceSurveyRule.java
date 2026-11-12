package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.PriceSurvey;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.PriceRatingCounts;

/**
 * 가격 평가 분포 {@code proposed.priceSurvey} 만들기(FR-039, ROC-317, ADR 2026-11-12-price-survey). SQL을 부르지 않고 이미 센 답별 수로만
 * 계산한다. 서버만 계산한다(AI에 맡기지 않는다, CLAUDE.md).
 *
 * <ul>
 * <li>응답 수 = 세 수의 합이고, 비율 = 답별 수 ÷ 응답 수를 전환율과 같은 규칙({@link ConversionRate#of})으로 반올림한다(0~1, 소수 셋째 자리
 * HALF_UP 한 번, 끝의 0 제거). 응답이 0이면 비율은 모두 {@code null}이다(0으로 채우지 않는다).</li>
 * <li>소표본은 응답 수가 기준값 <b>미만</b>일 때다. 정확히 기준값이면 소표본이 아니고, 응답 0건은 소표본이다({@link SmallSampleRule}과 같은 방향).</li>
 * <li>기준값은 설정 {@code rocket.dashboard.small-sample-price-ratings}(기본 30건)다. 고유 조회자 기준({@code small-sample-viewers})과 따로
 * 정하고 서로 영향을 주지 않는다. 30건은 팀 합의 전 제안값이라 코드에 두지 않는다.</li>
 * </ul>
 */
@Component
public final class PriceSurveyRule {

	private final int minResponses;

	/**
	 * @param minResponses 소표본이 아니려면 필요한 최소 응답 수. 1 이상이어야 한다(0 이하면 응답 0건도 소표본이 아니게 되어 "응답 없음은 소표본"과 맞지
	 * 않으므로 기동하지 않는다)
	 */
	public PriceSurveyRule(@Value("${rocket.dashboard.small-sample-price-ratings}") int minResponses) {
		if (minResponses < 1) {
			throw new IllegalArgumentException(
					"rocket.dashboard.small-sample-price-ratings는 1 이상이어야 한다: " + minResponses);
		}
		this.minResponses = minResponses;
	}

	/** 답별 수로 응답 수·비율·소표본 여부를 만든다. 응답이 없으면 수는 0, 비율은 {@code null}, 소표본은 {@code true}다. */
	public PriceSurvey survey(PriceRatingCounts counts) {
		long responses = counts.responses();
		return new PriceSurvey(responses, counts.expensive(), counts.fair(), counts.cheap(),
				rate(counts.expensive(), responses), rate(counts.fair(), responses), rate(counts.cheap(), responses),
				responses < this.minResponses);
	}

	/** 기준값. */
	public int minResponses() {
		return this.minResponses;
	}

	private static BigDecimal rate(long count, long responses) {
		return ConversionRate.of(count, responses);
	}

}
