package com.naeilmarket.rocket.ai.job.service;

import java.util.LinkedHashMap;
import java.util.Map;

import com.naeilmarket.rocket.ai.client.AiJobError;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;
import com.naeilmarket.rocket.common.error.ErrorCode;

/**
 * 실패({@code FAILED})한 인사이트 작업의 AI 오류를 사용자에게 보여 줄 오류로 바꾼다(ROC-213,
 * docs/adr/2026-11-09-insight-failure-codes.md). 작업 조회 응답({@code GET /ai-jobs/{jobId}})의 {@code error}에만 쓰고, 보관소에는 AI의 원래
 * 오류를 그대로 둔다(내부 로그가 AI 코드·사유를 쓴다).
 *
 * <ul>
 * <li>코드: AI의 {@code NO_DATA}(고유 조회자 0명, 표본 부족)만 {@value #NO_DATA}, 나머지({@code AI_UNAVAILABLE}·
 * {@code INSIGHT_VALIDATION_FAILED}·{@code INTERNAL_ERROR}, 모르는 코드, 코드 없음, {@code error} 없음)는 모두
 * {@value #INSIGHT_FAILED}.</li>
 * <li>message: 서버가 정한 한글 문장. AI가 쓴 message는 쓰지 않는다. {@value #NO_DATA}는 접수 때 거절({@link ErrorCode#NO_DATA})과 같은
 * 문장이다.</li>
 * <li>details: {@code traceId}(식별자 모양일 때만)와 {@code attempts}(AI가 {@code details}에 정수로 줬을 때만). 값이 없는 키는 뺀다.
 * {@code failedAttempts}를 비롯한 AI의 다른 값은 싣지 않는다.</li>
 * </ul>
 */
public final class InsightFailureMapper {

	/** 작업 종류(보관소의 {@code type}). {@code InsightService.TYPE}과 같다. */
	public static final String TYPE = "insight";

	static final String NO_DATA = "NO_DATA";

	static final String INSIGHT_FAILED = "INSIGHT_FAILED";

	static final String INSIGHT_FAILED_MESSAGE = "인사이트를 만들지 못했습니다. 잠시 후 다시 시도해 주세요.";

	private InsightFailureMapper() {
	}

	/** 이 규칙을 쓰는 작업 종류인지. */
	public static boolean applies(String type) {
		return TYPE.equals(type);
	}

	/**
	 * @param job {@code FAILED}인 인사이트 작업
	 * @return 사용자에게 보낼 오류. {@code error}가 없는 작업도 {@value #INSIGHT_FAILED}를 돌려준다
	 */
	public static AiJobError userError(StoredAiJob job) {
		AiJobError aiError = job.error();
		String code = userCode(aiError);
		String message = NO_DATA.equals(code) ? ErrorCode.NO_DATA.message() : INSIGHT_FAILED_MESSAGE;
		return new AiJobError(code, message, details(job, aiError));
	}

	/** AI 오류 code에 대응하는 사용자용 code. */
	static String userCode(AiJobError aiError) {
		return (aiError != null && NO_DATA.equals(aiError.code())) ? NO_DATA : INSIGHT_FAILED;
	}

	private static Map<String, Object> details(StoredAiJob job, AiJobError aiError) {
		Map<String, Object> details = new LinkedHashMap<>();
		String traceId = AiJobErrorDetails.traceId(job, aiError);
		if (traceId != null && AiJobLog.isRecognizableTraceId(traceId)) {
			details.put("traceId", traceId);
		}
		Integer attempts = AiJobErrorDetails.detailAttempts(aiError);
		if (attempts != null) {
			details.put("attempts", attempts);
		}
		return details;
	}

}
