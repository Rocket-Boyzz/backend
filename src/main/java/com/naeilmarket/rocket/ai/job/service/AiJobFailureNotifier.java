package com.naeilmarket.rocket.ai.job.service;

/**
 * AI 작업이 {@code FAILED}가 된 것을 운영자에게 알리는 지점(공통 ADR-014: 최초 포함 3번 모두 실패한 작업은 backend가 운영자 알림을 남긴다).
 *
 * <p>
 * 알림 채널(Slack 등)이 정해지면 이 인터페이스의 구현만 바꾼다. 지금은 {@link LoggingAiJobFailureNotifier}가 구조화 로그 한 줄을 남긴다.
 * 작업당 한 번만 부른다(보관소가 진행 중에서 {@code FAILED}로 바뀐 것을 처음 본 호출만). 구현은 개인 단위 데이터를 더하지 않는다.
 */
public interface AiJobFailureNotifier {

	void notifyFailed(AiJobFailure failure);

}
