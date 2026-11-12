package com.naeilmarket.rocket.ai.job.service;

import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import com.naeilmarket.rocket.ai.client.AiJob;
import com.naeilmarket.rocket.ai.client.AiJobError;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.job.dto.AiJobResponse;
import com.naeilmarket.rocket.ai.client.AiServerClient;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;
import com.naeilmarket.rocket.ai.job.store.AiJobStore.Update;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.error.ForwardedErrorException;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;

/**
 * AI 작업 조회 {@code GET /ai-jobs/{jobId}}(API 명세서 §12, 공통 ADR-043, docs/adr/2026-11-04-insight-jobs.md).
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>확인 순서: 기업 아님 403 {@code FORBIDDEN}(경로 규칙이 먼저 거른다) → 작업 없음·보관 기간 지남 404 {@code JOB_NOT_FOUND} → 다른 기업의
 * 작업 403 {@code FORBIDDEN_COMPANY}. 소유 확인은 저장된 작업의 기업 ID와 토큰의 계정 ID로 하고, AI 서버를 부르기 전에 끝낸다.</li>
 * <li>메모리에 없으면(서버 재시작·보관 기간 지남·상한 정리) 종류별 저장소({@link AiJobProgressHandler#findArchived})에서 찾는다. 지금은 인사이트
 * 완료 결과만 DB에 있다(ROC-203, 공통 ADR-053). 찾은 작업도 같은 소유 확인을 하고 AI를 부르지 않는다.</li>
 * <li><b>갱신은 조회할 때만 한다</b>(스케줄러 없음). 저장된 작업이 {@code CREATED}·{@code RUNNING}일 때만 {@link AiServerClient#getJob}으로
 * AI에 물어 메모리를 갱신하고, {@code COMPLETED}·{@code FAILED}는 AI를 다시 부르지 않고 메모리 값을 준다.</li>
 * <li>AI 조회가 실패하면(연결·시간 초과·오류 응답) 그 오류를 그대로 전달하고 작업은 바꾸지 않는다. 다음 폴링이 다시 시도한다. 단 AI가 404
 * {@code JOB_NOT_FOUND}(AI 쪽에서 작업이 사라짐)를 주면 메모리의 작업도 지워 404 {@code JOB_NOT_FOUND}를 준다. 지우지 않으면 같은 작업이 진행 중으로
 * 남아 같은 기업·상품·기간의 다시 접수가 계속 이 죽은 작업으로 돌아간다.</li>
 * <li>작업이 {@code FAILED}가 된 것을 처음 본 호출만 운영자 알림({@link AiJobFailureNotifier})을 보낸다. 알림이 실패해도 응답은 준다.</li>
 * <li>작업 종류별 후처리({@link AiJobProgressHandler})가 있으면 갱신 앞뒤에 부른다(1차 분석의 네이버 단계, ROC-195). 없는 종류는 동작이 그대로다.
 * 진행 중에는 {@code WAITING}(1차 분석이 네이버 조회를 기다림)도 포함한다.</li>
 * <li>실패한 <b>인사이트</b>의 응답 {@code error}는 AI의 오류가 아니라 사용자용 코드·고정 문구다(표본 부족 {@code NO_DATA}, 그 외 {@code INSIGHT_FAILED},
 * {@link InsightFailureMapper}). 보관소에는 AI의 원래 오류를 두고 응답할 때만 바꾸며, AI 코드·시도별 사유 종류는 {@code FAILED}를 처음 본 순간 내부 로그
 * {@code AI_JOB_FAILURE_DETAIL}로 남긴다(ROC-213). 다른 종류는 AI의 오류를 그대로 준다.</li>
 * <li>갱신으로 상태나 traceId가 바뀌었을 때만 {@code AI_JOB_UPDATED}(INFO, {@link AiJobLog})를 남긴다. 2초 폴링마다 남기지 않는다(ROC-118).</li>
 * </ul>
 */
@Service
public class AiJobService {

	private static final Logger logger = LoggerFactory.getLogger(AiJobService.class);

	private static final String AI_JOB_NOT_FOUND = "JOB_NOT_FOUND";

	private final AiJobStore store;

	private final AiServerClient client;

	private final AiJobFailureNotifier notifier;

	private final Clock clock;

	/** 작업 종류 → 후처리. 종류 하나에 하나다(둘이면 기동하지 않는다). */
	private final Map<String, AiJobProgressHandler> handlers;

	public AiJobService(AiJobStore store, AiServerClient client, AiJobFailureNotifier notifier, Clock clock,
			ObjectProvider<AiJobProgressHandler> handlers) {
		this.store = store;
		this.client = client;
		this.notifier = notifier;
		this.clock = clock;
		this.handlers = handlers.orderedStream()
			.collect(Collectors.toUnmodifiableMap(AiJobProgressHandler::type, Function.identity()));
	}

	/**
	 * 자사 작업의 상태·결과.
	 * @param requestId 이 요청의 requestId. AI 호출의 {@code X-Request-Id}와 운영자 알림에 쓴다
	 * @throws BusinessException 401 {@code UNAUTHORIZED}, 403 {@code FORBIDDEN}, 404 {@code JOB_NOT_FOUND}, 403
	 * {@code FORBIDDEN_COMPANY}, AI 호출 실패 시 503 {@code AI_UNAVAILABLE}·504 {@code AI_TIMEOUT}
	 * @throws ForwardedErrorException AI가 공통 오류 형식으로 준 오류(404 {@code JOB_NOT_FOUND} 제외)
	 */
	public StoredAiJob get(AuthenticatedAccount account, String jobId, String requestId) {
		Ownership.requireCompany(account);
		Optional<StoredAiJob> stored = this.store.find(jobId);
		if (stored.isEmpty()) {
			StoredAiJob archived = findArchived(jobId).orElseThrow(AiJobService::notFound);
			Ownership.requireOwnedBy(account, archived.companyId());
			return archived;
		}
		StoredAiJob job = stored.get();
		Ownership.requireOwnedBy(account, job.companyId());
		return job.isActive() ? refresh(job, requestId) : job;
	}

	/**
	 * 작업 조회 응답({@link #get}과 같은 확인·갱신). 완료 작업이 저장된 기록이면 그 ID({@code insightId}, ROC-230)를 싣는다. 기록 ID를 찾지
	 * 못하면(저장 전·저장 실패·DB 오류) 키를 빼고 응답은 그대로 준다.
	 * @throws BusinessException {@link #get}과 같다
	 * @throws ForwardedErrorException {@link #get}과 같다
	 */
	public AiJobResponse view(AuthenticatedAccount account, String jobId, String requestId) {
		StoredAiJob job = get(account, jobId, requestId);
		return AiJobResponse.from(job, archivedId(job, requestId), errorFor(job));
	}

	/**
	 * 응답에 싣는 오류. 실패한 인사이트는 AI의 오류를 사용자용 코드·문구로 바꾼다({@link InsightFailureMapper}, ROC-213). 다른 종류는 AI의 오류를
	 * 그대로 준다(FE가 AI 코드로 읽는다).
	 */
	private static AiJobError errorFor(StoredAiJob job) {
		if (job.status() == AiJobStatus.FAILED && InsightFailureMapper.applies(job.type())) {
			return InsightFailureMapper.userError(job);
		}
		return job.error();
	}

	private UUID archivedId(StoredAiJob job, String requestId) {
		AiJobProgressHandler handler = this.handlers.get(job.type());
		if (handler == null || job.status() != AiJobStatus.COMPLETED) {
			return null;
		}
		try {
			return handler.archivedId(job).orElse(null);
		}
		catch (RuntimeException ex) {
			logger.warn("could not look up the stored record id of the job; omitted it: jobId={} requestId={} reason={}",
					job.jobId(), requestId, ex.getClass().getSimpleName());
			return null;
		}
	}

	/** 메모리에 없는 작업을 종류별 저장소에서 찾는다(지금은 인사이트 완료 결과만 저장한다, ROC-203). */
	private Optional<StoredAiJob> findArchived(String jobId) {
		for (AiJobProgressHandler handler : this.handlers.values()) {
			Optional<StoredAiJob> archived = handler.findArchived(jobId);
			if (archived.isPresent()) {
				return archived;
			}
		}
		return Optional.empty();
	}

	/**
	 * 진행 중인 작업을 AI에 물어 갱신한다(작업 조회 때와 인사이트 재접수 때 같은 규칙을 쓴다). 진행 중에서 {@code FAILED}가 된 것을
	 * 처음 본 호출만 운영자 알림을 보낸다. 그 종류의 후처리({@link AiJobProgressHandler})가 있으면 보관 전후에 부른다. 상태나 traceId가
	 * 바뀌었으면 {@code AI_JOB_UPDATED}를 한 번 남긴다.
	 * @param job 보관소에서 읽은 진행 중 작업
	 * @param requestId 이 요청의 requestId
	 * @return 갱신한 뒤의 작업(아직 진행 중이거나 끝남)
	 * @throws BusinessException 404 {@code JOB_NOT_FOUND}(AI가 작업을 모르거나 그사이 보관소에서 사라짐, 보관소에서도 지움), AI 호출
	 * 실패 시 503 {@code AI_UNAVAILABLE}·504 {@code AI_TIMEOUT}
	 * @throws ForwardedErrorException AI가 공통 오류 형식으로 준 오류(404 {@code JOB_NOT_FOUND} 제외)
	 */
	public StoredAiJob refresh(StoredAiJob job, String requestId) {
		AiJobProgressHandler handler = this.handlers.get(job.type());
		// 종류마다 응답 본문 상한이 다를 수 있다(이미지 base64를 주는 종류는 더 크다). 핸들러가 없으면 기본 상한이다.
		int maxResponseBytes = (handler != null) ? handler.maxResponseBytes()
				: AiServerClient.DEFAULT_MAX_RESPONSE_BYTES;
		AiJob ai;
		try {
			ai = this.client.getJob(job.jobId(), requestId, maxResponseBytes);
		}
		catch (ForwardedErrorException ex) {
			if (ex.getStatus().value() == 404 && AI_JOB_NOT_FOUND.equals(ex.getCode())) {
				this.store.remove(job.jobId());
				onRemoved(this.handlers.get(job.type()), job.jobId());
				logger.warn("AI no longer knows the job; dropped it from memory: jobId={} requestId={}", job.jobId(),
						requestId);
				throw notFound();
			}
			throw ex;
		}
		AiJob toStore = (handler != null) ? handler.beforeStore(job, ai) : ai;
		Update update = this.store.apply(job.jobId(), toStore).orElseThrow(AiJobService::notFound);
		AiJobLog.updatedIfChanged(update.previousStatus(), update.previousTraceId(), update.job(),
				AiJobErrorDetails.traceId(update.job(), update.job().error()), requestId);
		if (update.newlyFailed()) {
			notifyFailed(update.job(), requestId);
		}
		if (handler != null) {
			afterStore(handler, update.job(), ai, requestId);
		}
		return update.job();
	}

	private static void onRemoved(AiJobProgressHandler handler, String jobId) {
		if (handler == null) {
			return;
		}
		try {
			handler.onRemoved(jobId);
		}
		catch (RuntimeException ex) {
			logger.error("AI job progress handler failed on removal: jobId={} reason={}", jobId,
					ex.getClass().getSimpleName());
		}
	}

	private static void afterStore(AiJobProgressHandler handler, StoredAiJob updated, AiJob ai, String requestId) {
		try {
			handler.afterStore(updated, ai, requestId);
		}
		catch (RuntimeException ex) {
			// 후처리 오류가 작업 조회 응답을 막지 않는다. 다음 조회 때 다시 불린다.
			logger.error("AI job progress handler failed: jobId={} type={} requestId={} reason={}", updated.jobId(),
					updated.type(), requestId, ex.getClass().getSimpleName());
		}
	}

	private void notifyFailed(StoredAiJob job, String requestId) {
		AiJobError error = job.error();
		AiJobFailure failure = new AiJobFailure(job.jobId(), AiJobErrorDetails.traceId(job, error), job.type(),
				(error != null) ? error.code() : null, AiJobErrorDetails.attempts(job, error), this.clock.instant(),
				requestId);
		try {
			this.notifier.notifyFailed(failure);
		}
		catch (RuntimeException ex) {
			// 알림 채널의 오류가 작업 조회 응답을 막지 않는다. 이 작업은 이미 FAILED로 바뀌어 다시 알리지 않으므로 오류를 남긴다.
			logger.error("failed to notify the failed AI job: jobId={} requestId={} reason={}", job.jobId(), requestId,
					ex.getClass().getSimpleName());
		}
		if (InsightFailureMapper.applies(job.type())) {
			// 알림 채널이 바뀌어도 원인 기록은 남도록 알림 구현 밖에서 한 번 남긴다(ROC-213).
			try {
				AiJobLog.insightFailureDetail(job, InsightFailureMapper.userCode(error), requestId);
			}
			catch (RuntimeException ex) {
				// 작업은 이미 FAILED로 바뀌어 이 로그를 다시 남길 기회가 없고, 로그 오류가 작업 조회 응답을 막아서도 안 된다. 원인 내용은 쓰지 않는다.
				logger.error("failed to log the failure detail of the AI job: jobId={} requestId={} reason={}",
						job.jobId(), requestId, ex.getClass().getSimpleName());
			}
		}
	}

	private static BusinessException notFound() {
		return new BusinessException(ErrorCode.JOB_NOT_FOUND);
	}

}
