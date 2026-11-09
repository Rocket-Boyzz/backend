package com.naeilmarket.rocket.ai.job.service;

import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;

/**
 * 요청 ↔ AI 작업을 잇는 INFO 로그(ROC-118, 공통 ADR-013·019, docs/adr/2026-11-05-ai-job-request-log.md). 인사이트·설명 초안·1차 분석 접수와
 * 작업 조회가 같은 형식을 쓰도록 이곳에만 형식을 둔다. 운영자 알림 {@code AI_JOB_FAILED}({@link LoggingAiJobFailureNotifier})와 같이 이벤트 이름 +
 * key=value 한 줄이다.
 *
 * <ul>
 * <li>{@code AI_JOB_ACCEPTED jobId type status requestId}: 접수한 작업을 보관한 직후 한 번.</li>
 * <li>{@code AI_JOB_REUSED jobId type status requestId}: 인사이트 접수가 같은 키의 진행 중 작업이나 같은 날 저장된 완료 결과(ROC-203)를
 * 돌려줄 때.</li>
 * <li>{@code AI_JOB_UPDATED jobId type from to traceId requestId}: 조회 갱신으로 상태나 traceId가 바뀌었을 때만. 2초 폴링마다 남기지 않는다.</li>
 * <li>{@code AI_JOB_FAILURE_DETAIL jobId type traceId aiCode userCode reasons requestId}: 실패한 인사이트를 처음 본 순간 한 번(ROC-213).</li>
 * </ul>
 *
 * <p><b>식별자만 남긴다.</b> 한 줄 소개·상품 입력·AI result·오류 message/details, 기업·상품 ID는 넣지 않는다. jobId는 보관 전에
 * {@code [A-Za-z0-9_-]{1,64}}로 검사한 값, type은 상수, requestId는 {@code RequestIdFilter}가 만든 값이다. traceId만 AI가 준 문자열 그대로라
 * 식별자 모양이 아니면 {@value #UNRECOGNIZED}로 바꾼다(줄바꿈으로 로그 줄을 꾸밀 수 없게, {@code AiServerClient}의 code 처리와 같은 방식). 운영자 알림
 * {@code AI_JOB_FAILED}도 {@link #traceId(String)}로 같은 검사를 한다.
 */
public final class AiJobLog {

	private static final Logger logger = LoggerFactory.getLogger(AiJobLog.class);

	static final String UNRECOGNIZED = "(unrecognized)";

	/** 로그에 그대로 남길 traceId 모양(LangSmith·Langfuse의 UUID·16진수 ID를 담는 넉넉한 범위). */
	private static final Pattern TRACE_ID = Pattern.compile("[A-Za-z0-9_.:-]{1,128}");

	/** 실패 원인 로그에 그대로 남길 AI 오류 code 모양(대문자 스네이크 케이스 이름을 담는 넉넉한 범위). */
	private static final Pattern ERROR_CODE = Pattern.compile("[A-Za-z0-9_]{1,64}");

	private AiJobLog() {
	}

	/** 접수한 작업을 보관한 직후. */
	public static void accepted(StoredAiJob job, String requestId) {
		logger.info("AI_JOB_ACCEPTED jobId={} type={} status={} requestId={}", job.jobId(), job.type(), job.status(),
				requestId);
	}

	/** 접수 요청에 새 작업 대신 진행 중 작업을 돌려줄 때. */
	public static void reused(StoredAiJob job, String requestId) {
		logger.info("AI_JOB_REUSED jobId={} type={} status={} requestId={}", job.jobId(), job.type(), job.status(),
				requestId);
	}

	/** 접수 요청에 새 작업 대신 DB에 저장된 같은 날 완료 결과를 돌려줄 때(ROC-203). {@code jobId}는 저장 전에 검사한 값이다. */
	public static void reusedCompleted(String jobId, String type, String requestId) {
		logger.info("AI_JOB_REUSED jobId={} type={} status={} requestId={}", jobId, type, AiJobStatus.COMPLETED,
				requestId);
	}

	/**
	 * 조회 갱신 결과. 상태가 바뀌었거나 보관된 traceId가 달라졌을(처음 알게 된 경우 포함) 때만 남긴다. 바뀜 판단은 보관소의 최상위
	 * traceId({@link StoredAiJob#traceId()})로만 한다. 이미 끝난 작업은 이전 값과 지금 값이 같아 다시 남지 않는다.
	 * @param previousStatus 갱신 전 상태
	 * @param previousTraceId 갱신 전 보관된 traceId. 몰랐으면 {@code null}
	 * @param updated 갱신 뒤 작업
	 * @param traceId 로그에 남길 traceId. 작업의 traceId, 없으면 오류 details의 traceId({@code AI_JOB_FAILED}와 같은 값)
	 * @param requestId 이 조회 요청의 requestId(접수 때와 다른 값이다. jobId로 이어 찾는다)
	 */
	static void updatedIfChanged(AiJobStatus previousStatus, String previousTraceId, StoredAiJob updated,
			String traceId, String requestId) {
		boolean statusChanged = previousStatus != updated.status();
		boolean traceIdChanged = updated.traceId() != null && !updated.traceId().equals(previousTraceId);
		if (!statusChanged && !traceIdChanged) {
			return;
		}
		logger.info("AI_JOB_UPDATED jobId={} type={} from={} to={} traceId={} requestId={}", updated.jobId(),
				updated.type(), previousStatus, updated.status(), traceId(traceId), requestId);
	}

	/**
	 * 실패한 인사이트 작업의 원인(ROC-213). 작업이 {@code FAILED}가 된 것을 처음 본 순간 작업당 한 번, 운영자 알림 {@code AI_JOB_FAILED} 바로
	 * 뒤에 남긴다(WARN: 알림 한 줄과 겹쳐 ERROR 알림이 두 번 나가지 않게 한다). 운영자는 jobId로 이 줄을 찾아 AI의 오류 코드와 시도별 사유 종류를 본다.
	 * 사용자에게는 {@code userCode}만 간다.
	 *
	 * <p>
	 * AI가 쓴 message·details 원문은 남기지 않는다. 사유는 {@link FailureReasonKinds}가 종류 토큰만 뽑은 값이고, AI 코드·traceId는 식별자
	 * 모양이 아니면 {@value #UNRECOGNIZED}로 바꾼다.
	 * @param job {@code FAILED}가 된 작업(AI의 원래 오류를 가진 보관소 사본)
	 * @param userCode 사용자 응답에 나가는 오류 code
	 * @param requestId 실패를 처음 확인한 조회 요청의 requestId
	 */
	static void insightFailureDetail(StoredAiJob job, String userCode, String requestId) {
		logger.warn("AI_JOB_FAILURE_DETAIL jobId={} type={} traceId={} aiCode={} userCode={} reasons={} requestId={}",
				job.jobId(), job.type(), traceId(AiJobErrorDetails.traceId(job, job.error())),
				errorCode((job.error() != null) ? job.error().code() : null), userCode,
				FailureReasonKinds.of(job.error()), requestId);
	}

	/** 로그에 남길 traceId. 모르면 {@code null}, 식별자 모양이 아니면 {@value #UNRECOGNIZED}. */
	static String traceId(String traceId) {
		if (traceId == null) {
			return null;
		}
		return isRecognizableTraceId(traceId) ? traceId : UNRECOGNIZED;
	}

	/** 식별자 모양의 traceId인지. 로그와 사용자 응답({@link InsightFailureMapper})이 같은 검사를 쓴다. */
	static boolean isRecognizableTraceId(String traceId) {
		return TRACE_ID.matcher(traceId).matches();
	}

	/**
	 * 로그에 남길 AI 오류 code. 모르면 {@code null}, 식별자 모양이 아니면 {@value #UNRECOGNIZED}. 운영자 알림 {@code AI_JOB_FAILED}와 원인 로그
	 * {@code AI_JOB_FAILURE_DETAIL}이 같은 검사를 쓴다(ROC-213).
	 */
	static String errorCode(String code) {
		if (code == null) {
			return null;
		}
		return ERROR_CODE.matcher(code).matches() ? code : UNRECOGNIZED;
	}

}
