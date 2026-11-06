package com.naeilmarket.rocket.insight.dto;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonInclude;

import com.naeilmarket.rocket.ai.client.AiJobStatus;

/**
 * 인사이트 접수 응답(API 명세서 §11, 202). 화면은 {@code statusUrl}이나 {@code jobId}로 작업 조회({@code GET /ai-jobs/{jobId}})를 2초마다
 * 부른다. 같은 날 결과를 다시 쓴 {@code COMPLETED} 응답에는 결과가 없으므로 화면은 바로 작업 조회를 한 번 해 결과를 받는다.
 * @param jobId AI 서버가 만든 작업 ID. 같은 기업·상품·기간의 진행 중 작업이 있으면 그 작업의 ID다(공통 ADR-043)
 * @param type 늘 {@code insight}
 * @param status 작업의 지금 상태. 새로 접수했으면 {@code CREATED}, 같은 날 결과를 다시 쓰면 {@code COMPLETED}
 * @param statusUrl 작업 조회 경로({@code /api/v1/ai-jobs/{jobId}})
 * @param regenerableAt 같은 날 결과를 다시 쓴 {@code COMPLETED}일 때만: 새로 만들 수 있는 시각(다음 KST 자정, ISO 8601 UTC, ROC-221). 그
 * 밖에는 키를 뺀다
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record InsightAcceptedResponse(String jobId, String type, AiJobStatus status, String statusUrl,
		Instant regenerableAt) {

}
