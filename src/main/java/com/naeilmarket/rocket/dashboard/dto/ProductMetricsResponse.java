package com.naeilmarket.rocket.dashboard.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * 상품 지표 응답(API 명세서 §10, 지표 정의 초안 ROC-157 7절). 핵심 지표(ROC-134), 일·주 추이 {@code trend}(ROC-135), 고객군
 * {@code segments}(ROC-136)를 싣고, 상품 전체·추이 칸·고객군 칸마다 소표본 여부 {@code smallSample}(ROC-137)을 싣는다.
 *
 * <p>
 * 데이터 없음(기간 안 {@code product_view}·{@code virtual_purchase} 0건, 또는 운영 기간과 겹치지 않음, 초안 5.3절)이면 {@code core} 값은
 * 모두 0이고 {@code core.smallSample}은 {@code true}(고유 조회자 0명), {@code conversionRate}는 {@code null}, {@code trend}는 빈
 * 배열, {@code segments}는 세 배열이 빈 객체다.
 *
 * <p>
 * 기업에는 집계 값만 준다. 소비자 ID·닉네임 등 개인을 알 수 있는 값을 넣지 않는다. 장바구니 지표는 넣지 않는다(BR-008).
 * @param conversionRate 고유 구매자 ÷ 고유 조회자(0~1, 소수 셋째 자리 HALF_UP). 고유 조회자가 0이면 {@code null}
 * @param trend {@code range.unit}(일·주) 칸의 추이. 날짜 오름차순. 데이터 없음(기간 안 조회·구매 0건)이거나 운영 기간과 겹치지 않으면 빈
 * 배열이다
 * @param segments 연령대·성별·연령대×성별 고객군. 데이터 없음이거나 운영 기간과 겹치지 않으면 세 배열이 빈 객체({@link Segments#EMPTY})다
 */
public record ProductMetricsResponse(UUID productId, Range range, CollectionInfo collection, Core core,
		BigDecimal conversionRate, List<TrendPoint> trend, Segments segments) {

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

	/**
	 * 핵심 지표. 정수 그대로 준다(천 단위 쉼표는 화면이 붙인다).
	 * @param smallSample 상품 전체의 고유 조회자가 소표본 기준(설정, 기본 30명) 미만이면 {@code true}(초안 5.1절, ROC-137). 데이터
	 * 없음이면 고유 조회자 0명이라 {@code true}다
	 */
	public record Core(long views, long purchases, long uniqueViewers, long uniqueBuyers, boolean smallSample) {
	}

	/**
	 * 추이의 한 칸(지표 정의 초안 3.3·3.4절). 칸 T는 하루, 또는 월요일에 시작하는 한 주 중 조회 범위 안의 날들이다.
	 *
	 * <p>
	 * <b>{@code uniqueBuyers}는 {@link Core#uniqueBuyers()}와 뜻이 다르다.</b> 핵심 지표는 "기간 안에 구매한 소비자"이고, 추이는 "전환한
	 * 조회자" = T의 고유 조회자 중 T 안 첫 조회 시각부터 전환 기간(기본 7일) 안에 구매한 소비자다. 구매가 T 밖이어도 세고, 한 소비자가 여러 칸에서
	 * 조회했으면 칸마다 따로 센다. 그래서 칸별 고유 수를 더해도 {@code core}와 같지 않다. {@code views}·{@code purchases}는 더하면
	 * {@code core}와 같다.
	 * @param period 일 단위는 그 날짜, 주 단위는 그 주 월요일(Asia/Seoul). 범위가 주 중간에 시작해도 월요일이다
	 * @param days 이 칸에서 센 날 수. 일 단위는 1, 주 단위는 범위 안의 날 수 1~7
	 * @param purchases 이 칸 안에 구매한 {@code virtual_purchase} 행 수(구매한 날짜 기준)
	 * @param uniqueBuyers 전환한 조회자 수(위 설명)
	 * @param conversionRate {@code uniqueBuyers ÷ uniqueViewers}(0~1, 소수 셋째 자리 HALF_UP). 고유 조회자가 0이면 {@code null}
	 * @param smallSample 이 칸의 {@code uniqueViewers}가 소표본 기준 미만이면 {@code true}(초안 5.1절, ROC-137). {@code core}와 따로
	 * 판단하고, 조회자가 없는 칸은 {@code true}다
	 */
	public record TrendPoint(LocalDate period, int days, long views, long purchases, long uniqueViewers,
			long uniqueBuyers, BigDecimal conversionRate, boolean smallSample) {
	}

	/**
	 * 고객군(지표 정의 초안 4절). 고객군은 이벤트 행의 {@code ageGroup}·{@code gender}(기록 시점 값)로 나눈다. 데이터가 있으면 칸 수는 늘 5·2·10이고
	 * 순서는 고정이다(조회자 0인 칸도 빼지 않는다). 연령대×성별보다 잘게 나누지 않는다(ADR-016).
	 * @param ageGroup 10대·20대·30대·40대·50대+ 순서 5칸
	 * @param gender 여·남 순서 2칸
	 * @param ageGroupGender 연령대 우선(10대·여, 10대·남, 20대·여, …, 50대+·남) 10칸. 이름은 {@code {연령대}·{성별}}(가운데 점 U+00B7)
	 */
	public record Segments(List<SegmentPoint> ageGroup, List<SegmentPoint> gender,
			List<SegmentPoint> ageGroupGender) {

		/** 데이터 없음 모양. 객체는 그대로 두고 세 배열만 비운다(초안 5.3절). */
		public static final Segments EMPTY = new Segments(List.of(), List.of(), List.of());

	}

	/**
	 * 고객군 한 칸(초안 2·4절). 산식은 {@link Core}와 같다: 기간 안 그 고객군의 {@code product_view} 고유 소비자 수와
	 * {@code virtual_purchase} 고유 소비자 수. 추이의 전환 기간(7일)과는 관계없다.
	 * @param group 고객군 이름. 연령대·성별은 저장값 그대로(예: 30대, 여), 교차는 {@code 30대·여}
	 * @param rate {@code uniqueBuyers ÷ uniqueViewers}(0~1, 소수 셋째 자리 HALF_UP). 고유 조회자가 0이면 {@code null}(구매자만 있는 칸도
	 * {@code null})
	 * @param smallSample 이 칸의 고유 조회자가 기준값(기본 30명) 미만이면 {@code true}(초안 5.1절, ROC-137). 조회자 0명 칸도 {@code true}
	 */
	public record SegmentPoint(String group, long uniqueViewers, long uniqueBuyers, BigDecimal rate,
			boolean smallSample) {
	}

}
