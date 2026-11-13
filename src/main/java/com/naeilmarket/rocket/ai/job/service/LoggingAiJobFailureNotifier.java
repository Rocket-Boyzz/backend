package com.naeilmarket.rocket.ai.job.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Component;

/**
 * 실패한 AI 작업을 ERROR 로그 한 줄로 남기는 운영자 알림 구현. 로그 수집·알림 규칙이 {@code AI_JOB_FAILED}로 찾는다. 기업 ID·상품 ID·
 * 소비자 ID·지표 값·AI가 쓴 메시지는 남기지 않는다(AIR-016). traceId와 code는 AI가 준 문자열이라 식별자 모양이 아니면
 * {@code (unrecognized)}로 남긴다({@link AiJobLog#traceId(String)}, ROC-118. code는 {@link AiJobLog#errorCode(String)}, ROC-213).
 */
@Component
class LoggingAiJobFailureNotifier implements AiJobFailureNotifier {

	private static final Logger logger = LoggerFactory.getLogger(LoggingAiJobFailureNotifier.class);

	@Override
	public void notifyFailed(AiJobFailure failure) {
		logger.error("AI_JOB_FAILED jobId={} traceId={} type={} code={} attempts={} occurredAt={} requestId={}",
				failure.jobId(), AiJobLog.traceId(failure.traceId()), failure.type(), AiJobLog.errorCode(failure.code()),
				failure.attempts(), failure.occurredAt(), failure.requestId());
	}

}
