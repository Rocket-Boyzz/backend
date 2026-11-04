package com.naeilmarket.rocket.introdraft.dto;

import com.naeilmarket.rocket.ai.client.AiJobStatus;

/**
 * 설명 초안 접수 응답(API 명세서 §6, 202). 인사이트 접수 응답({@code InsightAcceptedResponse})과 같은 모양이다. 화면은 {@code statusUrl}로
 * 작업 조회({@code GET /ai-jobs/{jobId}})를 부른다.
 * @param jobId AI 서버가 만든 작업 ID
 * @param type 늘 {@code intro_draft}
 * @param status 접수 직후 상태(AI가 준 값, 보통 {@code CREATED})
 * @param statusUrl 작업 조회 경로({@code /api/v1/ai-jobs/{jobId}})
 */
public record IntroDraftAcceptedResponse(String jobId, String type, AiJobStatus status, String statusUrl) {

}
