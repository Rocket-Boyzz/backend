package com.naeilmarket.rocket.dashboard.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * 상품 지표 응답(API 명세서 §10, 지표 정의 초안 ROC-157 7절). 이번(ROC-134)에는 핵심 지표까지만 싣는다. 추이 {@code trend}(ROC-135),
 * 고객군 {@code segments}(ROC-136), 소표본 {@code smallSample}(ROC-137)은 각 작업이 필드를 더한다.
 *
 * <p>
 * 기업에는 집계 값만 준다. 소비자 ID·닉네임 등 개인을 알 수 있는 값을 넣지 않는다. 장바구니 지표는 넣지 않는다(BR-008).
 * @param conversionRate 고유 구매자 ÷ 고유 조회자(0~1, 소수 셋째 자리 HALF_UP). 고유 조회자가 0이면 {@code null}
 */
public record ProductMetricsResponse(UUID productId, Range range, CollectionInfo collection, Core core,
		BigDecimal conversionRate) {

	/**
	 * 실제로 계산한 기간(Asia/Seoul 날짜, 양 끝 포함). 요청 기간이 운영 기간과 겹치지 않으면 요청 기간 그대로다.
	 * @param unit {@code day}·{@code week}. 요청 값을 그대로 돌려준다
	 */
	public record Range(LocalDate from, LocalDate to, String unit, String timezone) {
	}

	/**
	 * 수집 정보. 화면의 "데이터 없음" 안내(수집 시작일)와 수집 기준 문구에 쓴다.
	 * @param listedAt 처음 진열된 시각(반응 수집 시작)
	 */
	public record CollectionInfo(Instant listedAt, String basis) {
	}

	/** 핵심 지표. 정수 그대로 준다(천 단위 쉼표는 화면이 붙인다). */
	public record Core(long views, long purchases, long uniqueViewers, long uniqueBuyers) {
	}

}
