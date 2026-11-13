package com.naeilmarket.rocket.insight.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.JudgementCard;

/**
 * AI 서버 {@code POST /ai/v1/insights} 본문의 {@code input}(ai#67 {@code docs/api/insight-input.md} 3절, ADR
 * 2026-11-04-insight-input). 대시보드 지표 응답과 같은 계산으로 backend가 만들고, AI 서버는 값을 고치거나 계산하지 않는다(공통 ADR-030).
 *
 * <p>
 * 개인 단위 데이터(소비자 ID·개별 이벤트), 기업 ID, 상품명, 기업이 쓴 문장은 넣지 않는다.
 * @param range 고른 기간(대시보드 응답 {@code range}와 같다)
 * @param collectionBasis 수집 기준 문장(FR-038)
 * @param smallSampleRule 소표본 기준 문장(예: "고유 조회자 30명 미만"). 숫자는 설정값으로 만든다
 * @param smallSample 상품 전체가 소표본인지(ADR-039)
 * @param metrics 한국어 지표 이름 → 숫자. 값이 없는 지표는 키를 넣지 않는다({@code null}도 {@code 0}도 아니다). 순서는 정해져 있다
 * @param smallSampleGroups 소표본 고객군 이름(앞말 포함). 없으면 빈 배열
 * @param keyTargetGroups 핵심 타깃 후보 고객군 이름(앞말 포함). 대시보드와 같은 순서(전환율 높은 순, 같으면 연령대 → 성별 → 연령대×성별)다. 없으면 빈 배열
 * @param keyTargetGap 핵심 타깃 1·2위 판정 코드(ROC-212, 공통 ADR-058 제안). 후보가 2개 미만이면 {@code null}이고 <b>키를 넣지 않는다</b>. 1·2위 전환율 차이 값은
 * {@code metrics}의 {@code 핵심 타깃 1·2위 전환율 차이(%p)}에 있다
 * @param judgements 서버 판정 카드. 대시보드 응답 {@code proposed.judgements}를 바꾸지 않고 그대로 싣는다
 */
public record AiInsightInput(Range range, String collectionBasis, String smallSampleRule, boolean smallSample,
		Map<String, BigDecimal> metrics, List<String> smallSampleGroups, List<String> keyTargetGroups,
		@JsonInclude(JsonInclude.Include.NON_NULL) KeyTargetGap keyTargetGap, List<JudgementCard> judgements) {

	/**
	 * 핵심 타깃 1·2위 차이의 판정 코드. backend가 정하고 AI는 코드만 읽는다(공통 ADR-058 제안).
	 * @param code {@code close}(차이가 기준 1%p 미만, 동률 포함) 또는 {@code distinct}(이상). 대시보드 {@code proposed.keyTargetGap.code}와 같다
	 */
	public record KeyTargetGap(String code) {
	}

	/**
	 * @param from 시작일 YYYY-MM-DD(Asia/Seoul, 포함)
	 * @param to 종료일 YYYY-MM-DD(Asia/Seoul, 포함)
	 * @param unitLabel 지표 이름 앞 칸 단위. 인사이트는 늘 {@code 주}
	 * @param timezone 늘 {@code Asia/Seoul}
	 */
	public record Range(String from, String to, String unitLabel, String timezone) {
	}

}
