package com.naeilmarket.rocket.ai.job.service;

import com.naeilmarket.rocket.ai.client.AiJob;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;

/**
 * 작업 종류({@link #type()})별로 작업 조회 갱신({@link AiJobService#refresh}) 앞뒤에 끼우는 후처리(ROC-195,
 * docs/adr/2026-11-04-idea-analysis.md). 1차 아이디어 분석이 AI의 {@code WAITING}을 보고 네이버 조회 단계를 시작하고, 완료 결과에
 * backend 값(한 줄 소개·가격 통계)을 붙이는 데 쓴다. 핸들러가 없는 종류(인사이트·설명 초안)는 동작이 그대로다.
 *
 * <p>
 * 스케줄러가 아니다. 갱신은 여전히 조회할 때만 일어나고(docs/adr/2026-11-04-insight-jobs.md 사용자 결정 1) 이 핸들러도 그때만 불린다. 구현은 조회 요청을 오래 붙잡지 않는다(오래 걸리는 일은
 * 자기 스레드풀에 맡기고 바로 돌아온다).
 */
public interface AiJobProgressHandler {

	/** 맡는 작업 종류(보관소의 {@code type}). 종류 하나에 핸들러는 하나다. */
	String type();

	/**
	 * AI가 알려 준 작업을 보관소에 넣기 전에 바꾼다. 기본은 그대로 둔다. 보관소는 진행 중 작업만 바꾸므로 끝난 결과를 한 번만 고정한다.
	 * @param stored 갱신 전 보관 중인 작업(진행 중)
	 * @param ai AI 조회 응답
	 * @return 보관소에 넣을 작업
	 */
	default AiJob beforeStore(StoredAiJob stored, AiJob ai) {
		return ai;
	}

	/**
	 * 보관소를 갱신한 뒤에 부른다. 예외를 던지면 {@link AiJobService}가 ERROR 로그를 남기고 조회 응답은 그대로 준다.
	 * @param updated 갱신한 뒤의 작업
	 * @param ai AI 조회 응답(보관소는 {@code WAITING}의 결과를 보관하지 않으므로 기다리는 동안의 결과는 여기서만 볼 수 있다)
	 * @param requestId 이 조회 요청의 requestId
	 */
	default void afterStore(StoredAiJob updated, AiJob ai, String requestId) {
	}

	/**
	 * AI가 작업을 모른다(404)고 해서 보관소에서 지운 뒤에 부른다. 종류별 부가 기록을 함께 지우는 데 쓴다. 예외를 던지면 ERROR 로그만 남긴다.
	 */
	default void onRemoved(String jobId) {
	}

}
