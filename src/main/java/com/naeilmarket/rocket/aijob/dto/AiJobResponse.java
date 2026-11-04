package com.naeilmarket.rocket.aijob.dto;

import java.time.Instant;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.NullNode;

import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.aijob.persistence.AiJobEntry;

/**
 * AI 작업 조회 응답(200, API 명세서 §12). {@code traceId}는 없어도 {@code null}로 늘 넣는다. {@code result}는 {@code COMPLETED}일
 * 때만, {@code error}는 {@code FAILED}일 때만 넣고, AI가 주지 않았으면 JSON {@code null}이다(만들어 넣지 않는다).
 *
 * @param result AI 결과 JSON 그대로(해석하지 않음). {@code COMPLETED}가 아니면 필드가 없다
 * @param error {@link ErrorBody} 또는 JSON null. {@code FAILED}가 아니면 필드가 없다
 */
public record AiJobResponse(String jobId, String type, AiJobStatus status, String traceId, Instant createdAt,
		@JsonInclude(JsonInclude.Include.NON_NULL) JsonNode result,
		@JsonInclude(JsonInclude.Include.NON_NULL) Object error) {

	public static AiJobResponse from(AiJobEntry entry) {
		JsonNode result = null;
		Object error = null;
		if (entry.status() == AiJobStatus.COMPLETED) {
			result = (entry.result() != null) ? entry.result() : NullNode.getInstance();
		}
		if (entry.status() == AiJobStatus.FAILED) {
			error = (entry.error() != null)
					? new ErrorBody(entry.error().code(), entry.error().message(), entry.error().details())
					: NullNode.getInstance();
		}
		return new AiJobResponse(entry.jobId(), entry.type(), entry.status(), entry.traceId(), entry.createdAt(),
				result, error);
	}

	/** 실패한 작업의 {@code error}. AI가 준 값(클라이언트가 message 500자·details 8KB로 제한한 값)이다. */
	public record ErrorBody(String code, String message, Map<String, Object> details) {

	}

}
