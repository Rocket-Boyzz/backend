package com.naeilmarket.rocket.aijob.persistence;

import java.time.Instant;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

import com.naeilmarket.rocket.ai.client.AiJob;
import com.naeilmarket.rocket.ai.client.AiJobError;
import com.naeilmarket.rocket.ai.client.AiJobStatus;

/**
 * 메모리에 보관하는 AI 작업 하나(공통 ADR-043). 불변이고, 상태가 바뀌면 새 객체로 교체한다. DB에 저장하지 않는다(ADR-007).
 *
 * @param jobId backend가 만든 작업 ID({@code job_} + 영소문자·숫자 20자). 브라우저에 보이는 값
 * @param type 작업 종류(예: {@code intro_draft}). backend가 정한다
 * @param companyId 작업을 만든 기업. 조회 때 소유 확인에 쓴다
 * @param aiJobId AI 서버가 접수 응답으로 준 작업 ID. 응답에 내지 않는다
 * @param status 마지막으로 받은 상태
 * @param traceId AI가 준 실행 추적 ID. 없으면 {@code null}
 * @param result AI 결과 원본. 없으면 {@code null}
 * @param error 실패 정보. 없으면 {@code null}
 * @param createdAt 접수 시각
 * @param updatedAt 마지막 갱신 시각. 보관 기간을 이 시각부터 센다
 */
public record AiJobEntry(String jobId, String type, UUID companyId, String aiJobId, AiJobStatus status,
		String traceId, JsonNode result, AiJobError error, Instant createdAt, Instant updatedAt) {

	/** AI 서버에서 다시 받은 작업 상태로 바꾼 새 항목. 종류·소유 기업·AI 작업 ID·접수 시각은 그대로다. */
	public AiJobEntry refreshedWith(AiJob job, Instant now) {
		return new AiJobEntry(this.jobId, this.type, this.companyId, this.aiJobId, job.status(), job.traceId(),
				job.result(), job.error(), this.createdAt, now);
	}

	public boolean isInProgress() {
		return this.status == AiJobStatus.CREATED || this.status == AiJobStatus.RUNNING;
	}

	// 결과 본문(초안·분석 내용)이 로그에 통째로 찍히지 않게 한다.
	@Override
	public String toString() {
		return "AiJobEntry[jobId=" + this.jobId + ", type=" + this.type + ", status=" + this.status + ", traceId="
				+ this.traceId + ", hasResult=" + (this.result != null) + ", error="
				+ ((this.error != null) ? this.error.code() : null) + ", createdAt=" + this.createdAt + ", updatedAt="
				+ this.updatedAt + "]";
	}

}
