package com.naeilmarket.rocket.insight.service;

/**
 * AI 입력 {@code input.metrics}의 지표 이름(ai#67 {@code docs/api/insight-input.md} 4절, ADR 2026-11-04-insight-input). 이름은 backend가
 * 정하고(공통 ADR-030) AI 서버는 이름을 코드에 박지 않고 {@code metrics}에 있는지만 본다. 이름을 바꾸거나 지표를 더하면 ai 저장소에 알린다(프롬프트
 * 예시·평가 사례).
 *
 * <p>
 * 이름 = {@code {앞말} {지표}}. 앞말이 없으면 지표만 쓴다. 단위는 이름 끝에 둔다: 비율 {@code (%)}, 금액 {@code (원)}, 배수 {@code (배)}.
 * 카테고리 비교 지표 2개({@link #CATEGORY_BASELINE_RATE}, {@link #CATEGORY_RELATIVE_RESPONSE})는 ROC-199에서 더했다(ai 명세 4절 이름 그대로).
 * 고객군 비교 지표 2종({@link #SEGMENT_RELATIVE_TO_OVERALL}, {@link #KEY_TARGET_GAP})은 ROC-212에서 더했다(공통 ADR-058 제안, ai 명세 반영 대기).
 * 다른 기업 테스트 상품 평균 2개({@link #TEST_PRODUCTS_RATE}, {@link #TEST_PRODUCTS_VIEWERS})는 ROC-235에서 더했다(공통 ADR-060 제안, ai 명세 반영 대기:
 * 이름은 ai 명세(ROC-236)에서 확정되면 이 상수만 맞춘다).
 */
final class InsightMetricNames {

	/** 연령대×성별 앞말의 가운데 점(U+00B7). 대시보드 응답의 교차 고객군 이름과 같은 글자다. */
	private static final String DOT = "·";

	/** 인사이트 입력의 칸 단위. 늘 주 단위다(공통 ADR-040). */
	static final String WEEK_LABEL = "주";

	// 앞말(고객군). 추이 칸의 앞말은 "{칸 시작일} 주"다(trendPrefix).
	static final String AGE_GROUP_PREFIX = "연령대";

	static final String GENDER_PREFIX = "성별";

	static final String AGE_GROUP_GENDER_PREFIX = "연령대" + DOT + "성별";

	// 지표
	static final String VIEWS = "조회 수";

	static final String PURCHASES = "가상 구매 수";

	static final String UNIQUE_VIEWERS = "고유 조회자 수";

	static final String UNIQUE_BUYERS = "고유 가상 구매자 수";

	static final String CONVERSION_RATE = "가상 구매 전환율(%)";

	static final String CONVERSION_LOWER = "가상 구매 전환율 95% 구간 하한(%)";

	static final String CONVERSION_UPPER = "가상 구매 전환율 95% 구간 상한(%)";

	static final String UNIQUE_IMPRESSED = "고유 노출자 수";

	static final String IMPRESSION_VIEW_RATE = "노출 대비 조회율(%)";

	static final String PRICE_DIFF_RATE = "카테고리 중앙값 대비 가격 차이(%)";

	/** 같은 세부 카테고리 기존 상품 평균 전환율. */
	static final String CATEGORY_BASELINE_RATE = "같은 카테고리 기존 상품 평균 가상 구매 전환율(%)";

	/** 이 상품 전환율 ÷ 기존 상품 평균. 퍼센트가 아니라 배수라 × 100 하지 않는다. */
	static final String CATEGORY_RELATIVE_RESPONSE = "기존 상품 대비 상대 반응(배)";

	/** 같은 세부 카테고리 다른 기업 테스트 상품 평균 전환율(ROC-235, 공통 ADR-060). 대시보드 {@code testProducts.conversionRate} × 100이다. */
	static final String TEST_PRODUCTS_RATE = "같은 카테고리 다른 테스트 상품 평균 가상 구매 전환율(%)";

	/** 같은 세부 카테고리 다른 기업 테스트 상품 평균 고유 조회자 수(ROC-235). 대시보드 {@code testProducts.uniqueViewers} 그대로다. */
	static final String TEST_PRODUCTS_VIEWERS = "같은 카테고리 다른 테스트 상품 평균 고유 조회자 수";

	/** 고객군 전환율 ÷ 상품 전체 전환율(ROC-212, 앞말은 연령대·성별·연령대×성별). 퍼센트가 아니라 배수라 × 100 하지 않는다. */
	static final String SEGMENT_RELATIVE_TO_OVERALL = "전체 대비 배수(배)";

	/** 핵심 타깃 1위 − 2위 전환율(ROC-212, 앞말 없음). 단위는 퍼센트포인트라 대시보드 diff × 100이다. */
	static final String KEY_TARGET_GAP = "핵심 타깃 1·2위 전환율 차이(%p)";

	private InsightMetricNames() {
	}

	/** {@code {앞말} {지표}}. 상품 전체 지표는 앞말이 없어 이 이름 상수를 그대로 쓴다. */
	static String named(String prefix, String metric) {
		return prefix + " " + metric;
	}

	/** 추이 칸의 앞말. {@code period}는 칸 시작일(YYYY-MM-DD)이다. */
	static String trendPrefix(String period) {
		return period + " " + WEEK_LABEL;
	}

	/** 가격 지표의 이름. {@code amountUnit}은 {@code g}·{@code ml}이다. */
	static String unitPrice(String amountUnit) {
		return "테스트 상품 100" + amountUnit + "당 가격(원)";
	}

	static String categoryMedianPrice(String amountUnit) {
		return "카테고리 100" + amountUnit + "당 가격 중앙값(원)";
	}

	static String categoryP25Price(String amountUnit) {
		return "카테고리 100" + amountUnit + "당 가격 25% 값(원)";
	}

	static String categoryP75Price(String amountUnit) {
		return "카테고리 100" + amountUnit + "당 가격 75% 값(원)";
	}

}
