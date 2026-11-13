package com.naeilmarket.rocket.insight.persistence;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

/**
 * 저장된 AI 인사이트 완료 결과 한 행({@code "aiInsight"}, ROC-203, 공통 ADR-053).
 *
 * <p>기업·상품 ID는 소유 확인과 재사용 키에만 쓰고 응답·로그에 싣지 않는다.
 *
 * @param companyId 작업을 만든 기업
 * @param productId 대상 상품
 * @param fromDate 정규화한 요청 기간 시작일(KST, 포함)
 * @param toDate 정규화한 요청 기간 종료일(KST, 포함)
 * @param jobId AI 서버가 만든 작업 ID
 * @param traceId 실행 추적 ID. 모르면 {@code null}
 * @param result AI가 준 완료 결과 JSON 그대로
 * @param requestedAt 접수 시각
 * @param requestedDate {@code requestedAt}의 KST 날짜. 같은 날 재사용 기준이다
 * @param completedAt backend가 완료를 처음 본 시각
 */
public record AiInsight(UUID companyId, UUID productId, LocalDate fromDate, LocalDate toDate, String jobId,
		String traceId, JsonNode result, Instant requestedAt, LocalDate requestedDate, Instant completedAt) {

	// 결과(분석 내용)와 기업·상품 ID가 로그에 통째로 찍히지 않게 한다.
	@Override
	public String toString() {
		return "AiInsight[jobId=" + this.jobId + ", traceId=" + this.traceId + ", requestedDate=" + this.requestedDate
				+ "]";
	}

}
