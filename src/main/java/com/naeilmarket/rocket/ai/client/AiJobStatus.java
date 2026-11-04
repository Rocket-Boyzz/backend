package com.naeilmarket.rocket.ai.client;

/**
 * AI 작업 상태(AI 서버 API 명세서 §3 비동기 작업, 공통 ADR-013). 이 값들 밖의 값은 형식 이상으로 보고
 * 503 {@code AI_UNAVAILABLE}로 처리한다(클라이언트가 모르는 상태를 진행 중이나 완료로 추측하지 않는다).
 *
 * <p>{@link #WAITING}은 1차 아이디어 분석(ai#72, ROC-195)만 쓰는 AI 서버 상태다. 분류·요소 분해를 끝내고 backend가 네이버 조회 결과를 보내기를
 * 기다린다. 진행 중으로 보고, 브라우저 응답에는 {@link #RUNNING}으로 보인다(백엔드 API 명세서 §12는 상태 4개만 둔다,
 * docs/adr/2026-11-04-idea-analysis.md).
 */
public enum AiJobStatus {

	CREATED, RUNNING, WAITING, COMPLETED, FAILED;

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
