package com.naeilmarket.rocket.ai.job.dto;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.JsonNode;

import com.naeilmarket.rocket.ai.client.AiJobError;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;

/**
 * AI 작업 조회 응답(API 명세서 §12). 값이 없는 필드(아직 모르는 {@code traceId}, 끝나지 않은 작업의 {@code result}, 실패하지 않은 작업의
 * {@code error})는 {@code null}이 아니라 키를 빼서 화면의 선택 필드({@code traceId?}·{@code result?}·{@code error?})와 맞춘다.
 *
 * <p>
 * AI 서버의 {@code WAITING}(1차 분석이 backend의 네이버 조회를 기다림)은 {@code RUNNING}으로 보이고 결과를 싣지 않는다. 명세서 §12의 상태는
 * {@code CREATED}·{@code RUNNING}·{@code COMPLETED}·{@code FAILED} 4개뿐이고, 기다리는 동안의 1차 결과는 backend가 네이버 조회에만 쓴다
 * (docs/adr/2026-11-04-idea-analysis.md).
 *
 * <p>
 * 기업 ID·상품 ID는 싣지 않는다.
 * @param jobId AI 서버가 만든 작업 ID
 * @param type 작업 종류(예: insight)
 * @param status {@code CREATED}·{@code RUNNING}·{@code COMPLETED}·{@code FAILED}
 * @param traceId 실행 추적 ID. 생성 중에도 보인다(FR-041)
 * @param createdAt 접수한 시각(ISO 8601 UTC)
 * @param result 완료한 작업의 결과. AI가 준 JSON 그대로
 * @param error 실패한 작업의 오류. AI가 준 {@code code}·{@code message}·{@code details}
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AiJobResponse(String jobId, String type, AiJobStatus status, String traceId, Instant createdAt,
		JsonNode result, AiJobError error) {

	public static AiJobResponse from(StoredAiJob job) {
		boolean waiting = job.status() == AiJobStatus.WAITING;
		return new AiJobResponse(job.jobId(), job.type(), waiting ? AiJobStatus.RUNNING : job.status(), job.traceId(),
				job.createdAt(), waiting ? null : job.result(), job.error());
	}

	// 결과(분석 내용)가 로그에 통째로 찍히지 않게 한다.
	@Override
	public String toString() {
		return "AiJobResponse[jobId=" + this.jobId + ", type=" + this.type + ", status=" + this.status + ", traceId="
				+ this.traceId + "]";
	}

}
