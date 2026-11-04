package com.naeilmarket.rocket.ai.client;

/**
 * AI 서버의 접수 응답(202 {@code { jobId, type, status: "CREATED" }}). 응답에 다른 필드가 있어도 읽지 않는다.
 *
 * @param jobId AI 서버가 만든 작업 ID
 * @param type 작업 종류(예: insight)
 * @param status 접수 직후 상태(명세상 CREATED)
 */
public record AiJobAccepted(String jobId, String type, AiJobStatus status) {

}
