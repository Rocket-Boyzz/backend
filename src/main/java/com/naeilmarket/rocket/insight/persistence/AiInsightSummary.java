package com.naeilmarket.rocket.insight.persistence;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * 생성 기록 목록에 쓰는 저장된 인사이트 한 행의 요약({@code "aiInsight"}, ROC-230). 결과 JSON은 싣지 않는다.
 * @param id 결과 ID({@code "aiInsight".id})
 * @param completedAt backend가 완료를 처음 본 시각(생성 시각)
 * @param traceId 실행 추적 ID. 모르면 {@code null}
 * @param requestedDate 접수 시각의 KST 날짜. 오늘 만들었는지 판단한다
 */
public record AiInsightSummary(UUID id, Instant completedAt, String traceId, LocalDate requestedDate) {

}
