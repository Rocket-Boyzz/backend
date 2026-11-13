package com.naeilmarket.rocket.ai.job.store;

import java.time.Instant;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

import com.naeilmarket.rocket.ai.client.AiJobError;
import com.naeilmarket.rocket.ai.client.AiJobStatus;

/**
 * 서버 메모리에 보관 중인 AI 작업의 한 시점 사본. 보관소가 바꾸는 값이 아니라 읽은 시점의 값이다.
 *
 * <p>기업 ID는 소유 확인에만 쓰고 응답·로그에 싣지 않는다.
 *
 * @param jobId AI 서버가 만든 작업 ID
 * @param type 작업 종류(예: insight)
 * @param companyId 작업을 만든 기업(토큰의 계정 ID)
 * @param status 마지막으로 확인한 상태
 * @param traceId 실행 추적 ID. 아직 모르면 {@code null}
 * @param attempts AI가 알려 준 시도 횟수. 모르면 {@code null}
 * @param createdAt 접수한 시각. 보관 기간의 기준이다
 * @param result {@link AiJobStatus#COMPLETED}일 때 AI가 준 결과 JSON 원본. 아니면 {@code null}
 * @param error {@link AiJobStatus#FAILED}일 때 AI가 준 오류. 아니면 {@code null}
 * @param completedAt backend가 {@link AiJobStatus#COMPLETED}를 처음 본 시각(인사이트 생성 시각, ROC-221). 끝나지 않았으면 {@code null}
 */
public record StoredAiJob(String jobId, String type, UUID companyId, AiJobStatus status, String traceId,
		Integer attempts, Instant createdAt, JsonNode result, AiJobError error, Instant completedAt) {

	/**
	 * 아직 끝나지 않아 AI에 물어 갱신할 수 있는 상태인지({@code CREATED}·{@code RUNNING}·{@code WAITING}). {@code WAITING}(1차 분석이
	 * 네이버 조회 결과를 기다림)도 끝나지 않은 작업이라 보관소 상한 정리에서 지우지 않는다.
	 */
	public boolean isActive() {
		return isActive(this.status);
	}

	static boolean isActive(AiJobStatus status) {
		return status == AiJobStatus.CREATED || status == AiJobStatus.RUNNING || status == AiJobStatus.WAITING;
	}

	// 결과(분석 내용)와 기업 ID가 로그에 통째로 찍히지 않게 한다.
	@Override
	public String toString() {
		return "StoredAiJob[jobId=" + this.jobId + ", type=" + this.type + ", status=" + this.status + ", traceId="
				+ this.traceId + ", attempts=" + this.attempts + ", createdAt=" + this.createdAt + "]";
	}

}
