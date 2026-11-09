package com.naeilmarket.rocket.ai.job.service;

import com.naeilmarket.rocket.ai.client.AiJobError;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;

/**
 * 실패한 작업에서 실행 ID(traceId)와 시도 횟수를 꺼내는 규칙. 운영자 알림({@link AiJobFailure})과 인사이트 실패 응답·로그
 * ({@link InsightFailureMapper}, {@link AiJobLog})가 같은 값을 쓰도록 한 곳에 둔다.
 */
final class AiJobErrorDetails {

	private AiJobErrorDetails() {
	}

	/** 작업의 traceId, 없으면 오류 details의 traceId. */
	static String traceId(StoredAiJob job, AiJobError error) {
		if (job.traceId() != null) {
			return job.traceId();
		}
		return (detail(error, "traceId") instanceof String traceId) ? traceId : null;
	}

	/** AI가 알려 준 시도 횟수, 없으면 오류 details의 attempts. */
	static Integer attempts(StoredAiJob job, AiJobError error) {
		if (job.attempts() != null) {
			return job.attempts();
		}
		return detailAttempts(error);
	}

	/** 오류 details의 attempts. 정수가 아니거나 없으면 {@code null}. */
	static Integer detailAttempts(AiJobError error) {
		return (detail(error, "attempts") instanceof Integer attempts) ? attempts : null;
	}

	private static Object detail(AiJobError error, String key) {
		if (error == null || error.details() == null) {
			return null;
		}
		return error.details().get(key);
	}

}
