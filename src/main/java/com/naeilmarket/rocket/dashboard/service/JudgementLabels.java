package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.format.DateTimeFormatter;
import java.util.List;

import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.TrendPoint;

/**
 * 서버 판정의 화면 문구 모음(ROC-138, ADR 2026-11-03-dashboard-judgements). <b>모두 임시 문구다.</b> 요구사항·MVP 문서에 판정 문구 근거가 없고
 * 공통 ADR-029·040(제안)에도 문장이 없어, 사용자 결정(2026-11-03)대로 코드 값({@code code})과 임시 문구를 함께 내고 문구는 이 한 곳에 모은다.
 * 문구가 정해지면 이 클래스만 고친다.
 *
 * <ul>
 * <li>기준 숫자(30·100명, 1.2배)는 설정값에서 만든다. 문장에 숫자를 직접 쓰지 않는다.</li>
 * <li>퍼센트는 응답의 반올림한 0~1 값 × 100을 소수 첫째 자리로 쓴다(응답 값은 다시 반올림되지 않는다: 0.181 → 18.1%).</li>
 * <li>판정 카드 {@code basis}에는 응답 {@code metrics}에 있는 값이나 설정 기준값(30·100명, 1.2배 등)만 쓴다(ai PR #67
 * {@code docs/api/insight-input.md} 6절: AI 수치 검사가 근거 문장의 숫자를 응답 값과 맞춰 본다). 계산해 만든 값(날 수·개수·범위 끝 − 1)을 쓰지 않고,
 * 날짜는 ISO {@code YYYY-MM-DD}다(AI 검사가 {@code 10-19}를 숫자 둘로 읽는다).</li>
 * <li>금지 표현(적정가 확정·구매력 단정·출시 성공 보장·실제 매출)을 쓰지 않는다. 가상 구매 반응이라 "전환율", "후보"처럼 관찰 값만 말한다.</li>
 * </ul>
 */
final class JudgementLabels {

	static final String SAMPLE_CARD = "표본 충분도";

	static final String TREND_CARD = "기간 추이";

	static final String TARGET_CARD = "핵심 타깃";

	private static final DateTimeFormatter WEEK_NAME = DateTimeFormatter.ISO_LOCAL_DATE;

	private JudgementLabels() {
	}

	// ===== 표본 충분도 =====

	static String sampleLabel(SampleStage stage) {
		return switch (stage) {
			case INSUFFICIENT -> "판정 보류";
			case PRELIMINARY -> "예비";
			case JUDGEABLE -> "판정 가능";
		};
	}

	/** 조회자 수 카드의 보조 줄. 예: "표본 판정 가능 (100명 이상)". */
	static String sampleLongLabel(SampleStage stage, SampleStageRule rule) {
		String range = switch (stage) {
			case INSUFFICIENT -> rule.smallSampleViewers() + "명 미만";
			case PRELIMINARY -> rule.smallSampleViewers() + "명 이상 " + rule.judgeableViewers() + "명 미만";
			case JUDGEABLE -> rule.judgeableViewers() + "명 이상";
		};
		return "표본 " + sampleLabel(stage) + " (" + range + ")";
	}

	static String sampleBasis(long uniqueViewers, SampleStageRule rule) {
		int small = rule.smallSampleViewers();
		int judgeable = rule.judgeableViewers();
		return "고른 기간의 고유 조회자 " + uniqueViewers + "명입니다. " + small + "명 미만은 판정 보류, " + small + "명 이상 "
				+ judgeable + "명 미만은 예비, " + judgeable + "명 이상은 판정 가능입니다.";
	}

	// ===== 기간 추이 =====

	static String trendLabel(TrendJudgement.Code code) {
		return switch (code) {
			case RISING -> "상승";
			case FALLING -> "하락";
			case FLAT -> "변화 판정 없음";
			case INSUFFICIENT -> "판정 보류";
			case NOT_COMPARABLE -> "비교 불가";
		};
	}

	static String trendBasis(TrendJudgement.Result result, int smallSampleViewers) {
		return switch (result.code()) {
			case RISING -> week("첫 주", result.first(), result.firstInterval()) + "보다 "
					+ week("마지막 주", result.last(), result.lastInterval()) + "의 전환율 95% 구간이 높습니다.";
			case FALLING -> week("첫 주", result.first(), result.firstInterval()) + "보다 "
					+ week("마지막 주", result.last(), result.lastInterval()) + "의 전환율 95% 구간이 낮습니다.";
			case FLAT -> week("첫 주", result.first(), result.firstInterval()) + "와 "
					+ week("마지막 주", result.last(), result.lastInterval()) + "의 전환율 95% 구간이 겹쳐 변화를 판정하지 않습니다.";
			case INSUFFICIENT -> "첫 주 또는 마지막 주의 고유 조회자가 " + smallSampleViewers + "명 미만이라 판정하지 않습니다.";
			case NOT_COMPARABLE -> "고른 기간이 한 주 안이라 비교할 주가 없습니다.";
		};
	}

	/** 데이터 없음(기간 안 조회·구매 0건)일 때의 추이 판정 근거. */
	static String trendNoDataBasis() {
		return "고른 기간에 수집된 조회·구매가 없어 판정하지 않습니다.";
	}

	/** 예: "첫 주(2026-10-19 주) 25.0%(18.1~33.4%)". 날 수({@code days})는 쓰지 않는다(basis 규칙). */
	private static String week(String name, TrendPoint cell, WilsonInterval interval) {
		return name + "(" + WEEK_NAME.format(cell.period()) + " 주) "
				+ percent(cell.conversionRate()) + "%(" + percent(interval.roundedLower()) + "~"
				+ percent(interval.roundedUpper()) + "%)";
	}

	// ===== 핵심 타깃 =====

	static String targetInsufficientLabel() {
		return "판정 보류";
	}

	static String targetCandidatesLabel(int count) {
		return "후보 " + count + "개";
	}

	static String targetNoneLabel() {
		return "후보 없음";
	}

	/** 상품 전체가 소표본일 때. 고른 기간 기준으로 고객군 결론을 내리지 않는다(ADR-039). */
	static String targetInsufficientBasis(int smallSampleViewers) {
		return "고른 기간의 고유 조회자가 " + smallSampleViewers + "명 미만이라 고객군 결론을 내리지 않습니다.";
	}

	static String targetCandidatesBasis(List<String> groups, KeyTargetRule rule, BigDecimal overallRate) {
		return String.join(", ", groups) + ": " + targetConditions(rule, overallRate) + "보다 높습니다.";
	}

	static String targetNoneBasis(KeyTargetRule rule, BigDecimal overallRate) {
		return targetConditions(rule, overallRate) + "보다 높은 고객군이 없습니다.";
	}

	private static String targetConditions(KeyTargetRule rule, BigDecimal overallRate) {
		return "조회자 " + rule.minViewers() + "명 이상, 전체 전환율 대비 " + rule.lift().stripTrailingZeros().toPlainString()
				+ "배 이상, 95% 구간 하한이 전체 전환율(" + percent(overallRate) + "%)";
	}

	/**
	 * 0~1 값 × 100(소수 첫째 자리). 응답 값(소수 셋째 자리까지)을 넘기면 다시 반올림할 일이 없다. 더 긴 값이 들어와도 예외를 내지 않고 HALF_UP 한
	 * 번으로 쓴다(문구 때문에 응답 전체가 500이 되지 않게).
	 */
	static String percent(BigDecimal ratio) {
		return ratio.movePointRight(2).setScale(1, RoundingMode.HALF_UP).toPlainString();
	}

}
