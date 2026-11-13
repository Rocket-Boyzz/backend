package com.naeilmarket.rocket.dashboard.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * 상품 지표 응답(API 명세서 §10, 지표 정의 초안 ROC-157 7절). 핵심 지표(ROC-134), 일·주 추이 {@code trend}(ROC-135), 고객군
 * {@code segments}(ROC-136)를 싣고, 상품 전체·추이 칸·고객군 칸마다 소표본 여부 {@code smallSample}(ROC-137)을 싣는다. 서버 판정(윌슨 구간,
 * 표본 단계, 핵심 타깃, 기간 추이, 판정 카드)은 {@code proposed}(ROC-138)에 싣고, 가격 평가 분포 {@code proposed.priceSurvey}(FR-039, ROC-317)도 같은 곳에 싣는다.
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
 * @param proposed 서버 판정 묶음(ROC-138, 공통 ADR-029·040 제안). 늘 객체다. 계산할 수 없는 값은 {@code null}, 배열은 빈 배열이다
 */
public record ProductMetricsResponse(UUID productId, Range range, CollectionInfo collection, Core core,
		BigDecimal conversionRate, List<TrendPoint> trend, Segments segments, Proposed proposed) {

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

	/**
	 * 서버 판정 묶음(ROC-138, 공통 ADR-029·040 제안, ADR 2026-11-03-dashboard-judgements). 필드 이름은 frontend
	 * {@code ProposedDashboardMetrics}(design/ROC-57)를 따른다. 판정 기준값(30·100명, 1.2배)은 제안값이라 설정이고, 문구는 임시다.
	 * 한 줄 요약({@code summary})은 넣지 않는다. 카테고리 비교({@code categoryBaseline}, ROC-199)와 판정 카드 category·price는 있다.
	 *
	 * <p>
	 * 비율·구간 값은 모두 0~1이고({@code pricePosition.diffRate} 제외) {@link #conversionRate()}와 같은 반올림이다. 판정 비교는 반올림 전 값으로
	 * 한다.
	 * @param conversionInterval 상품 전체 전환율(고유 구매자 ÷ 고유 조회자)의 윌슨 95% 구간. 고유 조회자 0명이면 {@code null}
	 * @param previous 직전 칸 = 응답 {@code trend}(요청 {@code unit})의 끝에서 두 번째 칸. 칸이 2개 미만이면 {@code null}. 다른 필드는 그 칸 값
	 * 그대로이고 {@code viewRate}만 칸의 노출 집계로 센다
	 * @param impression 노출과 노출 대비 조회율. 고른 기간에 고유 노출자가 0명이면(운영 기간과 겹치지 않을 때 포함) {@code null}이고 키는 응답에 남는다
	 * @param pricePosition 테스트 상품 100g(ml)당 가격의 카테고리 안 위치. 조회 기간·이벤트와 관계없고(데이터 없음이어도 낸다), 낼 수 없으면
	 * {@code null}
	 * @param categoryBaseline 같은 세부 카테고리 기존 상품·다른 기업 테스트 상품의 평균과 비교(ROC-199, 공통 ADR-049 제안). 세부 카테고리(depth 3)가 아니거나
	 * 카테고리가 없거나 고른 기간이 운영 기간과 겹치지 않으면 {@code null}이고 키는 남는다
	 * @param sample 표본 충분도(상품 전체 고유 조회자, 고른 기간 기준 ADR-039)
	 * @param trendIntervals 응답 {@code trend}의 칸마다 전환율(전환한 조회자 ÷ 고유 조회자) 윌슨 95% 구간. {@code trend}와 같은 순서·개수
	 * @param segmentIntervals 연령대 5칸 다음 성별 2칸의 전환율 윌슨 95% 구간(연령대×성별 제외, frontend 주석). {@code segments}가 비면 빈 배열
	 * @param segmentRatios 고객군 전환율 ÷ 상품 전체 전환율(ROC-212, 공통 ADR-058 제안). 세 축 17칸(연령대 5 → 성별 2 → 연령대×성별 10, {@code segments}
	 * 칸 순서)이고 값이 없는 칸도 {@code ratio null}로 남긴다. {@code segments}가 비면 빈 배열
	 * @param keyTargetGroups 핵심 타깃 후보 고객군 이름. 전환율(소수 셋째 자리로 보이는 값) 높은 순이고, 같으면 연령대 → 성별 → 연령대×성별 순서를 지킨다(ROC-212).
	 * 없으면 빈 배열
	 * @param keyTargetGap 핵심 타깃 1·2위 전환율 차이와 근소 판정(ROC-212). 후보가 2개 미만이면 {@code null}이고 키는 남는다
	 * @param judgements 판정 카드. 늘 5장이고 순서는 sample → category → trend → target → price
	 * @param priceSurvey 가격 평가 분포(FR-039, ROC-317). 판정 카드·AI 입력과 따로 보여 주기만 하는 값이다. 늘 객체이고 응답이 없거나 데이터 없음이어도 키·모양은 같다
	 * ({@link PriceSurvey})
	 */
	public record Proposed(Interval conversionInterval, Previous previous, Impression impression,
			PricePosition pricePosition, CategoryBaseline categoryBaseline, Sample sample,
			List<PeriodInterval> trendIntervals, List<GroupInterval> segmentIntervals,
			List<SegmentRatio> segmentRatios, List<String> keyTargetGroups, KeyTargetGap keyTargetGap,
			List<JudgementCard> judgements, PriceSurvey priceSurvey) {
	}

	/**
	 * 가격 평가 분포(FR-039, 대시보드 SCR-023 "가격 평가 분포" 패널, ROC-317, ADR 2026-11-12-price-survey). 소비자가 주문한 이 테스트 상품의 가격을
	 * 비싸다·적절하다·싸다로 평가한 결과(ROC-314 {@code priceRating})를 센 값이다. 기간 기준은 평가 제출 시각이 아니라 <b>주문 시각</b>이고, 응답 단위는
	 * 평가 행 수(주문 품목 단위)다. 개인 단위 값(소비자·주문 ID)과 다른 상품·카테고리 평가는 넣지 않는다.
	 * @param responses 세 수의 합
	 * @param expensiveCount {@code expensive}(비싸다) 평가 수
	 * @param fairCount {@code fair}(적절하다) 평가 수
	 * @param cheapCount {@code cheap}(싸다) 평가 수
	 * @param expensiveRate {@code expensiveCount} ÷ {@code responses}(0~1, {@link ProductMetricsResponse#conversionRate()}와 같은 반올림). 응답이
	 * 없으면 {@code null}
	 * @param fairRate {@code fairCount} ÷ {@code responses}. 응답이 없으면 {@code null}
	 * @param cheapRate {@code cheapCount} ÷ {@code responses}. 응답이 없으면 {@code null}
	 * @param smallSample {@code responses}가 소표본 기준(설정 {@code rocket.dashboard.small-sample-price-ratings}, 기본 30건) 미만이면
	 * {@code true}. 응답 0건도 {@code true}. 고유 조회자 기준 소표본({@code core.smallSample})과 따로 판단한다
	 */
	public record PriceSurvey(long responses, long expensiveCount, long fairCount, long cheapCount,
			BigDecimal expensiveRate, BigDecimal fairRate, BigDecimal cheapRate, boolean smallSample) {
	}

	/** 윌슨 95% 구간(0~1). */
	public record Interval(BigDecimal lower, BigDecimal upper) {
	}

	/**
	 * 추이 칸 하나의 윌슨 95% 구간. {@code period}로 {@code trend} 칸과 짝짓는다.
	 * @param lower 칸의 고유 조회자가 0명이면 {@code null}
	 * @param upper 칸의 고유 조회자가 0명이면 {@code null}
	 */
	public record PeriodInterval(LocalDate period, BigDecimal lower, BigDecimal upper) {
	}

	/**
	 * 고객군 칸 하나의 윌슨 95% 구간. {@code group}으로 {@code segments} 칸과 짝짓는다.
	 * @param lower 칸의 고유 조회자가 0명이면 {@code null}
	 * @param upper 칸의 고유 조회자가 0명이면 {@code null}
	 */
	public record GroupInterval(String group, BigDecimal lower, BigDecimal upper) {
	}

	/**
	 * 고객군 한 칸의 전체 대비 배수(ROC-212, 공통 ADR-058 제안). {@code group}으로 {@code segments} 칸과 짝짓는다. 이름은 세 축에서 겹치지 않는다(연령대
	 * {@code 30대}, 성별 {@code 여}, 교차 {@code 30대·여}).
	 * @param ratio 고객군 전환율 ÷ 상품 전체 전환율(배). 정확한 분수 (고객군 구매자 × 전체 조회자) ÷ (고객군 조회자 × 전체 구매자)를 소수 둘째 자리 HALF_UP 한
	 * 번만 반올림한다(끝 0 제거). 고객군 조회자가 0명이거나 전체 전환율이 없거나 0이면 {@code null}
	 */
	public record SegmentRatio(String group, BigDecimal ratio) {
	}

	/**
	 * 핵심 타깃 1·2위 전환율 차이(ROC-212, 공통 ADR-058 제안). 화면에 보이는 값(소수 셋째 자리 전환율)끼리 비교한다.
	 * @param first 1위 후보 이름(앞말 없음, {@code keyTargetGroups}와 같은 이름)
	 * @param second 2위 후보 이름
	 * @param diff 1위 전환율 − 2위 전환율(0~1 비율). 보이는 두 값의 정확한 뺄셈이라 다시 반올림하지 않는다. 동률이면 0
	 * @param code {@code close}(차이가 설정 {@code rocket.dashboard.key-target-close-gap} 미만, 동률 포함) 또는 {@code distinct}(이상)
	 */
	public record KeyTargetGap(String first, String second, BigDecimal diff, String code) {
	}

	/**
	 * 직전 칸(주 단위는 직전 주, 일 단위는 전날)의 값. 카드의 변화량 줄에 쓴다. 값은 그 {@code trend} 칸 그대로다.
	 * @param conversionRate 그 칸의 전환율. 조회자 0명이면 {@code null}
	 * @param uniqueBuyers 그 칸의 전환한 조회자({@link TrendPoint#uniqueBuyers()}와 같은 뜻, {@code core}와 다름)
	 * @param viewRate 그 칸의 노출 대비 조회율(0~1, {@link Impression#viewRate()}와 같은 식·반올림). 칸의 날짜 범위(기간 경계에 잘린 칸은 잘린 범위)를 기간으로
	 * 세므로 칸 안에 노출과 조회가 모두 있는 소비자 ÷ 칸의 고유 노출자다. 칸의 고유 노출자가 0명이면 {@code null}. {@code trend} 칸에는 없고 이 값만
	 * 따로 센다
	 */
	public record Previous(BigDecimal conversionRate, long uniqueBuyers, long uniqueViewers, BigDecimal viewRate) {
	}

	/**
	 * 노출(목록·검색 등에서 상품이 보인 것, {@code impression} 이벤트).
	 * @param uniqueImpressed <b>고유 노출자</b> 수 = 기간 안 그 상품의 {@code impression} 이벤트가 있는 서로 다른 소비자 수(1 이상, 0명이면
	 * {@code impression} 자체가 {@code null}). {@link Core#uniqueViewers()}(상세 조회자)와 뜻이 다르다
	 * @param viewRate 노출 대비 조회율(0~1, {@link ProductMetricsResponse#conversionRate()}와 같은 반올림, 참고 지표, FR-047, ai
	 * {@code docs/metrics/dashboard-metrics.md} 2.4절) = <b>기간 안 그 상품의 {@code impression}과 {@code product_view}가 모두 있는</b> 서로
	 * 다른 소비자 수 ÷ 고유 노출자. 노출 없이 조회만 한 소비자는 분자에서 빠지므로 항상 0~1이다. 노출·조회 순서는 보지 않는다
	 */
	public record Impression(long uniqueImpressed, BigDecimal viewRate) {
	}

	/**
	 * 가격 위치(ROC-138, ROC-159 댓글 2026-11-02, ai {@code docs/data/category-price-stat.md} 4절, 공통 ADR-035·040 제안). 가격은 모두
	 * 100g(ml)당 원이다.
	 * @param diffRate (테스트 상품 100g(ml)당 가격(반올림 전) − {@code medianPrice}) ÷ {@code medianPrice}. 소수이고 0~1 범위가 아니다: 음수·1
	 * 초과일 수 있다(중앙값보다 싸면 음수, 중앙값의 3배면 2). {@link ProductMetricsResponse#conversionRate()}와 같은 반올림(소수 셋째 자리
	 * HALF_UP, 끝의 0 제거)
	 * @param medianPrice 세부 카테고리 기존 상품 100g(ml)당 가격 중앙값(ROC-123 통계 그대로)
	 * @param p25Price 25% 분위수(ROC-123 통계 그대로)
	 * @param p75Price 75% 분위수(ROC-123 통계 그대로)
	 * @param unitPrice 테스트 상품 100g(ml)당 가격, 화면 표시용 원 단위 HALF_UP. 이름은 frontend와 확정 필요
	 * @param amountUnit {@code g}·{@code ml}(카테고리 단위)
	 */
	public record PricePosition(BigDecimal diffRate, int medianPrice, int p25Price, int p75Price, long unitPrice,
			String amountUnit) {
	}

	/**
	 * 카테고리 비교(ROC-199, 공통 ADR-049 제안, ADR 2026-11-04-dashboard-category-baseline). 비교 대상은 이 테스트 상품과 같은 세부 카테고리의 진열 중인 기존
	 * 상품 평균이고, 다른 기업 테스트 상품 평균은 보여 주기만 한다. 평균은 상품마다 센 고유 구매자 합 ÷ 고유 조회자 합이고 상품별 값·상품 개수는 싣지 않는다.
	 * 최상위 {@code comparison}(API 명세서 §10)은 쓰지 않는다. 판정 비교는 반올림 전 값으로 한다.
	 * @param categoryName 세부 카테고리 이름
	 * @param conversionRate 기존 상품 평균 전환율(0~1, {@link ProductMetricsResponse#conversionRate()}와 같은 반올림). 기존 상품 고유 조회자 합이 0이면
	 * {@code null}
	 * @param conversionInterval 기존 상품 평균 전환율의 윌슨 95% 구간(ROC-205). 구매자 합·조회자 합으로 계산하고 {@link Proposed#conversionInterval()}과
	 * 같은 식·반올림이다. 보여 주기만 하고 판정에는 쓰지 않는다. 조회자 합이 0이면 {@code null}
	 * @param uniqueViewers 기존 상품의 상품별 고유 조회자 합
	 * @param smallSample {@code uniqueViewers}가 소표본 기준(설정, 기본 30명) 미만이면 {@code true}. 값은 소표본이어도 싣고 판정만 보류한다
	 * @param ratio 이 상품 전환율 ÷ 기존 평균(배, 소수 둘째 자리 HALF_UP). 이 상품 조회자 0명이거나 기존 평균이 없거나 0이면 {@code null}
	 * @param judgement 카테고리 대비 반응 판정(higher·similar·lower·insufficient). 판정 카드 {@code category}와 같은 값
	 * @param testProducts 다른 기업 테스트 상품 평균. 조회자가 있는 다른 기업의 테스트 상품이 2곳 미만이면 {@code null}
	 */
	public record CategoryBaseline(String categoryName, BigDecimal conversionRate, Interval conversionInterval,
			long uniqueViewers, boolean smallSample, BigDecimal ratio, Judgement judgement,
			TestProductsBaseline testProducts) {
	}

	/**
	 * 다른 기업 테스트 상품 평균. 보여 주기만 하고 판정에는 쓰지 않는다.
	 * @param conversionRate 평균 전환율. 고유 조회자 합이 0이면 {@code null}
	 * @param conversionInterval 평균 전환율의 윌슨 95% 구간(ROC-205, {@link CategoryBaseline#conversionInterval()}과 같은 방식). 고유 조회자 합이
	 * 0이면 {@code null}
	 * @param uniqueViewers 상품별 고유 조회자 합
	 * @param smallSample {@code uniqueViewers}가 소표본 기준 미만이면 {@code true}
	 */
	public record TestProductsBaseline(BigDecimal conversionRate, Interval conversionInterval, long uniqueViewers,
			boolean smallSample) {
	}

	/**
	 * 공통 판정 형식(공통 ADR-040 제안 {@code { tone, label }})에 코드 값을 더한 것.
	 * @param code 판정 코드(예: judgeable·rising·candidates). 문구가 바뀌어도 그대로다
	 * @param tone positive·neutral·caution·negative
	 * @param label 화면 문구(임시)
	 */
	public record Judgement(String code, String tone, String label) {
	}

	/**
	 * 표본 충분도. 조회자 수 카드의 보조 줄.
	 * @param label 예: "표본 판정 가능 (100명 이상)"(임시)
	 * @param shortLabel 모바일 짧은 문구 = {@code judgement.label}
	 */
	public record Sample(Judgement judgement, String label, String shortLabel) {
	}

	/**
	 * 판정 카드(공통 ADR-040·037 제안).
	 * @param key sample·category·trend·target·price
	 * @param label 카드 제목(임시)
	 * @param basis 판정 근거 문장(서버 문장, 임시)
	 */
	public record JudgementCard(String key, String label, Judgement judgement, String basis) {
	}

}
