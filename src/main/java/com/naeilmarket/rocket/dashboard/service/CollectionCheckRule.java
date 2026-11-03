package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 수집 점검(공통 ADR-029 제안, ADR 2026-11-03-dashboard-judgements). 조회 없는 구매 비율 = 기간 안 {@code product_view} 없이 구매한 고유
 * 소비자 ÷ 고유 구매자가 기준을 <b>넘으면</b> 점검 대상이다(정확히 기준값이면 대상이 아니다). 비교는 고유 수 그대로 곱해 한다(반올림 전).
 *
 * <ul>
 * <li>기준은 설정 {@code rocket.dashboard.collection-check-ratio}(기본 0.1 = 10%, 제안값)다.</li>
 * <li>결과는 응답에 넣지 않고 서버 WARN 로그로만 남긴다(사용자 결정 2026-11-03, 지표 정의 초안 2.3절 "대시보드 화면에는 내지 않는다").</li>
 * </ul>
 */
@Component
public final class CollectionCheckRule {

	private final BigDecimal maxRatio;

	/**
	 * @param maxRatio 0~1. 범위 밖이면 기동하지 않는다(1이면 점검 대상이 생기지 않는다)
	 */
	public CollectionCheckRule(@Value("${rocket.dashboard.collection-check-ratio}") BigDecimal maxRatio) {
		if (maxRatio == null || maxRatio.signum() < 0 || maxRatio.compareTo(BigDecimal.ONE) > 0) {
			throw new IllegalArgumentException("rocket.dashboard.collection-check-ratio는 0~1이어야 한다: " + maxRatio);
		}
		this.maxRatio = maxRatio;
	}

	/** 조회 없는 구매자 ÷ 고유 구매자 &gt; 기준이면 {@code true}. 고유 구매자가 0이면 {@code false}. */
	public boolean exceeds(long buyersWithoutView, long uniqueBuyers) {
		if (uniqueBuyers <= 0) {
			return false;
		}
		return BigDecimal.valueOf(buyersWithoutView)
			.compareTo(this.maxRatio.multiply(BigDecimal.valueOf(uniqueBuyers))) > 0;
	}

	/** 로그에 쓰는 비율({@link ConversionRate}와 같은 반올림). 고유 구매자가 0이면 {@code null}. */
	public BigDecimal ratio(long buyersWithoutView, long uniqueBuyers) {
		return ConversionRate.of(buyersWithoutView, uniqueBuyers);
	}

}
