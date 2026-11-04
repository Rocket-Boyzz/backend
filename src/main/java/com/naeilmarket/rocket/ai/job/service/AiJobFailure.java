package com.naeilmarket.rocket.ai.job.service;

import java.time.Instant;

/**
 * 운영자에게 알릴 실패한 AI 작업 한 건(공통 ADR-014: 실행 ID·기능·실패 사유·발생 시각). 개인 단위 데이터(소비자 ID)와 기업·상품 ID, 지표
 * 값은 넣지 않는다(AIR-016). AI가 쓴 오류 메시지·결과도 넣지 않는다.
 *
 * @param jobId AI 서버가 만든 작업 ID
 * @param traceId 실행 추적 ID(LangSmith·Langfuse). 모르면 {@code null}
 * @param type 기능(작업 종류, 예: insight)
 * @param code 실패 사유(AI 서버의 오류 code). 모르면 {@code null}
 * @param attempts AI가 시도한 횟수. 모르면 {@code null}
 * @param occurredAt backend가 실패를 처음 확인한 시각
 * @param requestId 실패를 처음 확인한 backend 요청의 requestId
 */
public record AiJobFailure(String jobId, String traceId, String type, String code, Integer attempts,
		Instant occurredAt, String requestId) {

}
