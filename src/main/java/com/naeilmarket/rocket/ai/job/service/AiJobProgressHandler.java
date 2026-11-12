package com.naeilmarket.rocket.ai.job.service;

import java.util.Optional;
import java.util.UUID;

import com.naeilmarket.rocket.ai.client.AiJob;
import com.naeilmarket.rocket.ai.client.AiServerClient;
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
	 * 이 종류의 AI 작업 조회 응답에서 읽을 수 있는 본문의 최대 바이트. 기본은 {@link AiServerClient#DEFAULT_MAX_RESPONSE_BYTES}다. 결과에 이미지
	 * base64처럼 큰 값이 들어 있는 종류(대표 이미지 생성, ROC-303)만 늘린다. 넘는 응답은 503 {@code AI_UNAVAILABLE}이다.
	 */
	default int maxResponseBytes() {
		return AiServerClient.DEFAULT_MAX_RESPONSE_BYTES;
	}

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

	/**
	 * 보관소(메모리)에 없는 작업을 이 종류의 저장소에서 찾는다. 작업 조회가 보관소에서 못 찾았을 때 부른다(인사이트 완료 결과, ROC-203·ADR-053).
	 * 기본은 저장하지 않는 종류라 비어 있다. 찾은 작업은 끝난 작업이어야 한다(AI에 다시 묻지 않는다).
	 */
	default Optional<StoredAiJob> findArchived(String jobId) {
		return Optional.empty();
	}

	/**
	 * 완료 작업이 저장된 기록의 ID(인사이트는 {@code "aiInsight".id}, ROC-230). 작업 조회 응답의 {@code insightId}다. 기본은 저장하지 않는
	 * 종류라 비어 있다. 예외를 던지면 {@link AiJobService}가 경고 로그를 남기고 키를 뺀다.
	 * @param job {@code COMPLETED}인 작업
	 */
	default Optional<UUID> archivedId(StoredAiJob job) {
		return Optional.empty();
	}

}
