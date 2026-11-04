package com.naeilmarket.rocket.aijob.dto;

import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.aijob.persistence.AiJobEntry;

/**
 * AI 작업 접수 응답(202, 공통 ADR-013). {@code jobId}는 backend가 만든 값이고 {@code statusUrl}로 작업을 조회한다.
 */
public record AiJobAcceptedResponse(String jobId, String type, AiJobStatus status, String statusUrl) {

	/** 작업 조회 경로 앞부분. {@code AiJobController}의 경로와 같다. */
	public static final String STATUS_URL_PREFIX = "/api/v1/ai-jobs/";

	public static AiJobAcceptedResponse from(AiJobEntry entry) {
		return new AiJobAcceptedResponse(entry.jobId(), entry.type(), entry.status(),
				STATUS_URL_PREFIX + entry.jobId());
	}

}
