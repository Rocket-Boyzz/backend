package com.naeilmarket.rocket.ai.job.dto;

import java.time.Instant;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.JsonNode;

import com.naeilmarket.rocket.ai.client.AiJobError;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;
import com.naeilmarket.rocket.dashboard.service.KstDateRange;

/**
 * AI 작업 조회 응답(API 명세서 §12). 값이 없는 필드(아직 모르는 {@code traceId}, 끝나지 않은 작업의 {@code result}, 실패하지 않은 작업의
 * {@code error}, 인사이트 완료가 아닌 작업의 {@code generatedAt}·{@code regenerableAt})는 {@code null}이 아니라 키를 빼서 화면의 선택
 * 필드와 맞춘다.
 *
 * <p>
 * AI 서버의 {@code WAITING}(1차 분석이 backend의 네이버 조회를 기다림)은 {@code RUNNING}으로 보이고 결과를 싣지 않는다. 명세서 §12의 상태는
 * {@code CREATED}·{@code RUNNING}·{@code COMPLETED}·{@code FAILED} 4개뿐이고, 기다리는 동안의 1차 결과는 backend가 네이버 조회에만 쓴다
 * (docs/adr/2026-11-04-idea-analysis.md).
 *
 * <p>
 * 인사이트는 같은 기업·상품·기간을 하루(KST, 접수일 기준)에 한 번 만든다(ROC-203·221, 공통 ADR-053). 완료한 인사이트에는 생성 시각과 새로 만들
 * 수 있는 시각을 싣는다(docs/adr/2026-11-06-insight-generation-times.md).
 *
 * <p>
 * 기업 ID·상품 ID는 싣지 않는다.
 * @param jobId AI 서버가 만든 작업 ID
 * @param type 작업 종류(예: insight)
 * @param status {@code CREATED}·{@code RUNNING}·{@code COMPLETED}·{@code FAILED}
 * @param traceId 실행 추적 ID. 생성 중에도 보인다(FR-041)
 * @param createdAt 접수한 시각(ISO 8601 UTC)
 * @param result 완료한 작업의 결과. AI가 준 JSON 그대로
 * @param error 실패한 작업의 오류 {@code code}·{@code message}·{@code details}. 인사이트는 사용자용 코드·고정 문구·{@code details}
 * ({@code traceId}·{@code attempts})이고(ROC-213, {@code InsightFailureMapper}), 다른 작업은 AI가 준 값 그대로다
 * @param generatedAt 완료한 인사이트만: 생성 시각(backend가 완료를 처음 본 시각, ISO 8601 UTC)
 * @param regenerableAt 완료한 인사이트만: 같은 기간을 새로 만들 수 있는 시각(접수일 다음 KST 자정, ISO 8601 UTC). 이미 지났으면 지금 새로
 * 만들 수 있다
 * @param insightId 완료한 인사이트가 DB에 저장됐을 때만: 저장된 기록 ID({@code "aiInsight".id}). 생성 기록 상세 조회
 * {@code GET /company/products/{productId}/insights/{insightId}}와 목록의 {@code id}에 쓴다(ROC-230). 저장 전·저장 실패면 키를 뺀다
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AiJobResponse(String jobId, String type, AiJobStatus status, String traceId, Instant createdAt,
		JsonNode result, AiJobError error, Instant generatedAt, Instant regenerableAt, UUID insightId) {

	/** 하루 한 번 만드는 작업 종류(인사이트). {@code InsightService.TYPE}과 같다. */
	private static final String INSIGHT = "insight";

	public static AiJobResponse from(StoredAiJob job) {
		return from(job, null);
	}

	/** @param insightId 완료 작업이 저장된 기록 ID. 없으면 {@code null}(인사이트 완료가 아닌 작업에는 넣지 않는다) */
	public static AiJobResponse from(StoredAiJob job, UUID insightId) {
		return from(job, insightId, job.error());
	}

	/**
	 * @param insightId 완료 작업이 저장된 기록 ID. 없으면 {@code null}
	 * @param error 응답에 싣는 오류. 실패한 인사이트는 사용자용 오류({@code InsightFailureMapper})를 넘기고, 다른 작업은 보관된 AI 오류다
	 */
	public static AiJobResponse from(StoredAiJob job, UUID insightId, AiJobError error) {
		boolean waiting = job.status() == AiJobStatus.WAITING;
		boolean completedInsight = INSIGHT.equals(job.type()) && job.status() == AiJobStatus.COMPLETED;
		return new AiJobResponse(job.jobId(), job.type(), waiting ? AiJobStatus.RUNNING : job.status(), job.traceId(),
				job.createdAt(), waiting ? null : job.result(), error,
				completedInsight ? job.completedAt() : null,
				completedInsight ? KstDateRange.nextKstMidnight(job.createdAt()) : null,
				completedInsight ? insightId : null);
	}

	// 결과(분석 내용)가 로그에 통째로 찍히지 않게 한다.
	@Override
	public String toString() {
		return "AiJobResponse[jobId=" + this.jobId + ", type=" + this.type + ", status=" + this.status + ", traceId="
				+ this.traceId + "]";
	}

}
