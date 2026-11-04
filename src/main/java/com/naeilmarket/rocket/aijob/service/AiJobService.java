package com.naeilmarket.rocket.aijob.service;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Service;

import com.naeilmarket.rocket.ai.client.AiJob;
import com.naeilmarket.rocket.ai.client.AiJobAccepted;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.client.AiServerClient;
import com.naeilmarket.rocket.aijob.persistence.AiJobEntry;
import com.naeilmarket.rocket.aijob.persistence.AiJobStore;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.error.ForwardedErrorException;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;

/**
 * AI 작업 만들기·조회(API 명세서 §12, 공통 ADR-013·014·043, docs/adr/2026-11-04-intro-draft-and-ai-jobs.md). 작업 종류와 상관없는
 * 공통 구현이라 설명 초안(ROC-196)·1차 분석(ROC-195)·인사이트(ROC-186)가 함께 쓴다. 종류별 입력 검사·중복 방지는 부르는 쪽이 한다.
 *
 * <p>진행 중 작업은 조회할 때 AI 서버에서 새로 받아 온다(백그라운드 폴링 없음). backend는 재시도하지 않는다(ADR-014). 화면의 다음 폴링이
 * 재시도 역할을 한다.
 */
@Service
public class AiJobService {

	private static final Logger logger = LoggerFactory.getLogger(AiJobService.class);

	/** {@link AiServerClient#getJob}이 받는 AI 작업 ID 모양. 접수 응답이 이 모양이 아니면 나중에 조회할 수 없어 받지 않는다. */
	private static final Pattern AI_JOB_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

	/** 로그에 그대로 남겨도 되는 AI 값(traceId) 모양. 아니면 줄바꿈 등으로 로그 줄을 꾸밀 수 있어 남기지 않는다. */
	private static final Pattern LOGGABLE_TRACE_ID = Pattern.compile("[A-Za-z0-9_.:-]{1,128}");

	private static final String UNRECOGNIZED = "(unrecognized)";

	private final AiJobStore store;

	private final AiServerClient aiServerClient;

	public AiJobService(AiJobStore store, AiServerClient aiServerClient) {
		this.store = store;
		this.aiServerClient = aiServerClient;
	}

	/**
	 * 저장소에 자리를 잡고 AI 서버에 접수한 뒤 작업을 만든다. ROC-196(설명 초안)·ROC-195(1차 분석)·ROC-186(인사이트)가 쓴다.
	 *
	 * <p><b>권한·입력 확인은 부르기 전에 한다.</b> 여기서는 하지 않는다. 자리가 없으면 AI를 부르지 않고 429다. 접수가 실패하면(전달된 AI
	 * 오류, 503·504) 작업을 만들지 않고 그 오류를 그대로 던진다.
	 * @param companyId 작업을 만든 기업(토큰의 기업 ID, {@code Ownership.requireCompany})
	 * @param type 작업 종류. 응답 {@code type}에 그대로 나간다(예: {@code intro_draft})
	 * @param submit AI 서버 접수 호출(예: {@code () -> aiServerClient.submit("/intro-drafts", body, requestId)})
	 * @throws BusinessException 저장소가 가득 차면 429 {@code TOO_MANY_REQUESTS}, 접수 응답의 AI 작업 ID를 조회에 쓸 수 없으면 503
	 * {@code AI_UNAVAILABLE}
	 */
	public AiJobEntry create(UUID companyId, String type, Supplier<AiJobAccepted> submit) {
		try (AiJobStore.Slot slot = this.store.reserve()) {
			AiJobAccepted accepted = submit.get();
			if (!AI_JOB_ID.matcher(accepted.jobId()).matches()) {
				// 이 값으로는 작업 조회 경로를 만들 수 없다. AI와 계약이 어긋난 것이라 원문은 남기지 않고 알린다.
				logger.warn("AI accepted a job with an unusable jobId: type={}", type);
				throw new BusinessException(ErrorCode.AI_UNAVAILABLE);
			}
			AiJobEntry entry = slot.fill(type, companyId, accepted);
			// 접수 응답부터 FAILED면 조회 때 AI를 다시 부르지 않으므로(끝난 작업) 여기서 한 번 남긴다.
			if (entry.status() == AiJobStatus.FAILED) {
				logFailed(entry, null);
			}
			return entry;
		}
	}

	/**
	 * 작업 조회. 확인 순서: 로그인 안 함 401·기업 아님 403 → 모양이 틀리거나 없거나 만료 404 {@code JOB_NOT_FOUND} → 다른 기업 403
	 * {@code FORBIDDEN_COMPANY} → 진행 중이면 AI에서 새로 받아 갱신. ROC-196·195·186의 작업 조회가 모두 이 메서드다.
	 * @param requestId 이 조회 요청의 requestId. AI 조회에 {@code X-Request-Id}로 넘긴다
	 * @throws ForwardedErrorException AI가 공통 오류 형식으로 돌려준 오류. 404 {@code JOB_NOT_FOUND}면 항목도 지운다
	 * @throws BusinessException 위 확인 순서의 오류, AI 호출 실패 503 {@code AI_UNAVAILABLE}·504 {@code AI_TIMEOUT}(항목은 그대로)
	 */
	public AiJobEntry find(AuthenticatedAccount account, String jobId, String requestId) {
		Ownership.requireCompany(account);
		AiJobEntry entry = this.store.find(jobId).orElseThrow(() -> new BusinessException(ErrorCode.JOB_NOT_FOUND));
		// 다른 기업의 작업이면 AI를 부르거나 결과를 읽기 전에 거절한다(BR-006, AC-10).
		Ownership.requireOwnedBy(account, entry.companyId());
		if (!entry.isInProgress()) {
			return entry;
		}

		AiJob job;
		try {
			job = this.aiServerClient.getJob(entry.aiJobId(), requestId);
		}
		catch (ForwardedErrorException ex) {
			if (ex.getStatus().value() == ErrorCode.JOB_NOT_FOUND.status().value()
					&& ErrorCode.JOB_NOT_FOUND.name().equals(ex.getCode())) {
				// AI 쪽 보관 기간이 지났다. 다시 물어도 결과가 없으므로 지우고, 다음 조회는 backend의 404다.
				this.store.remove(entry);
			}
			throw ex;
		}

		AiJobEntry refreshed = entry.refreshedWith(job, this.store.now());
		Optional<AiJobEntry> stored = this.store.replace(entry, refreshed);
		// 진행 중이던 항목을 이 요청이 FAILED로 바꿨을 때만 남긴다. 동시에 조회한 다른 요청은 교체에 실패해 다시 남기지 않는다.
		if (stored.orElse(null) == refreshed && refreshed.status() == AiJobStatus.FAILED) {
			logFailed(refreshed, job.attempts());
		}
		return stored.orElse(refreshed);
	}

	/**
	 * 3번 모두 실패한 작업의 운영자 알림 자리(ADR-014, 채널 미정 ROC-97). AI 서버는 최초 포함 3번 실패한 뒤에 FAILED를 준다. AI가 쓴
	 * message·details, 입력 내용, 기업 ID는 남기지 않는다. 작업이 FAILED가 되는 곳(접수 응답·조회 갱신)에서 한 번씩만 부른다.
	 * @param reportedAttempts AI 작업 조회의 {@code attempts}. 없으면 {@code error.details.attempts}를 쓴다
	 */
	private static void logFailed(AiJobEntry entry, Integer reportedAttempts) {
		String code = null;
		if (entry.error() != null) {
			code = ForwardedErrorException.isValidCode(entry.error().code()) ? entry.error().code() : UNRECOGNIZED;
		}
		String traceId = entry.traceId();
		if (traceId != null && !LOGGABLE_TRACE_ID.matcher(traceId).matches()) {
			traceId = UNRECOGNIZED;
		}
		logger.warn("AI job failed (operator alert): jobId={} type={} traceId={} code={} attempts={}", entry.jobId(),
				entry.type(), traceId, code, attempts(entry, reportedAttempts));
	}

	private static Integer attempts(AiJobEntry entry, Integer reportedAttempts) {
		if (reportedAttempts != null) {
			return reportedAttempts;
		}
		Object attempts = (entry.error() != null) ? entry.error().details().get("attempts") : null;
		return (attempts instanceof Integer value) ? value : null;
	}

}
