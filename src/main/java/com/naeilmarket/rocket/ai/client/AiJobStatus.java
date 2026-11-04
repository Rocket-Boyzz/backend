package com.naeilmarket.rocket.ai.client;

/**
 * AI 작업 상태(AI 서버 API 명세서 §3 비동기 작업, 공통 ADR-013). 이 네 값 밖의 값은 형식 이상으로 보고
 * 503 {@code AI_UNAVAILABLE}로 처리한다(클라이언트가 모르는 상태를 진행 중이나 완료로 추측하지 않는다).
 */
public enum AiJobStatus {

	CREATED, RUNNING, COMPLETED, FAILED;

	/**
	 * 정확히 같은 이름(대문자)만 받는다. 모르는 값이면 {@code null}.
	 */
	static AiJobStatus fromName(String name) {
		for (AiJobStatus status : values()) {
			if (status.name().equals(name)) {
				return status;
			}
		}
		return null;
	}

}
