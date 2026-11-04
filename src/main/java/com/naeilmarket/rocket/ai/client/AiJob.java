package com.naeilmarket.rocket.ai.client;

import tools.jackson.databind.JsonNode;

/**
 * AI 서버의 작업 조회 응답({@code GET /ai/v1/jobs/{jobId}}, 200). 응답에 다른 필드가 있어도 읽지 않는다.
 *
 * @param jobId 작업 ID
 * @param type 작업 종류(예: insight)
 * @param status 작업 상태
 * @param traceId 실행 추적 ID(LangSmith·Langfuse). 없으면 {@code null}
 * @param attempts 진행 중 시도 횟수. AI 서버가 주지 않으면 {@code null}
 * @param result 결과 JSON 원본. 없거나 JSON null이면 {@code null}. 내용 해석은 부르는 쪽이 한다
 * @param error 실패 정보. {@link AiJobStatus#FAILED}가 아니거나 AI가 주지 않으면 {@code null}
 */
public record AiJob(String jobId, String type, AiJobStatus status, String traceId, Integer attempts, JsonNode result,
		AiJobError error) {

	// 결과 본문(분석 내용)이 로그에 통째로 찍히지 않게 한다.
	@Override
	public String toString() {
		return "AiJob[jobId=" + this.jobId + ", type=" + this.type + ", status=" + this.status + ", traceId="
				+ this.traceId + ", attempts=" + this.attempts + ", hasResult=" + (this.result != null)
				+ ", error=" + ((this.error != null) ? this.error.code() : null) + "]";
	}

}
