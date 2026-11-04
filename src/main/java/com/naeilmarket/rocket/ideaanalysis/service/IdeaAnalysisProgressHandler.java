package com.naeilmarket.rocket.ideaanalysis.service;

import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.NullNode;
import tools.jackson.databind.node.ObjectNode;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import com.naeilmarket.rocket.ai.client.AiJob;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.client.AiServerClient;
import com.naeilmarket.rocket.ai.job.service.AiJobFailure;
import com.naeilmarket.rocket.ai.job.service.AiJobFailureNotifier;
import com.naeilmarket.rocket.ai.job.service.AiJobProgressHandler;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;
import com.naeilmarket.rocket.category.dto.CategoryPriceStatsResponse;
import com.naeilmarket.rocket.category.service.CategoryPriceStatService;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ForwardedErrorException;
import com.naeilmarket.rocket.ideaanalysis.service.IdeaAnalysisRecords.JobRecord;

/**
 * 1차 아이디어 분석 작업의 조회 때 후처리(ROC-195, docs/adr/2026-11-04-idea-analysis.md). 스케줄러 없이 작업 조회가 부를 때만 움직인다.
 *
 * <ul>
 * <li><b>WAITING</b>(AI가 분류·요소 분해를 끝내고 네이버 결과를 기다림): 접수 때 만든 기록이 있고, 네이버 단계가 시작 전이며 다음 시도 시각이 지났으면
 * 전용 스레드풀에 "네이버 조회 → {@code naver-results} 제출"을 맡기고 조회 요청은 바로 돌아간다. 같은 작업의 동시 조회는 기록의 단계를 원자적으로 바꿔
 * 한 번만 시작한다. 스레드풀이 가득 차 거절되면 되돌리고 다음 조회 때 다시 한다. 기록이 없으면 시작하지 않는다(WARN 한 번).</li>
 * <li><b>본문</b>: 네이버 단계는 단계별로 실패를 격리해 본문을 늘 만든다({@link NaverResultsCollector}). 만든 본문은 기록에 남아 다시 수집하지 않는다.
 * 1차 결과에 쓸 요소가 없으면(같은 입력이면 늘 같은 결과) 다시 하지 않고 {@code GAVE_UP}이다. 그 밖의 예상하지 못한 수집 오류는 최소 본문을 한 번 보낸다.</li>
 * <li><b>제출 결과</b>: 202·409 {@code JOB_NOT_WAITING}은 제출 완료. 409 {@code JOB_EXPIRED}·404는 제출 완료로 두고 WARN(다음 AI 조회가 끝을
 * 가져온다). 400은 같은 본문을 다시 보내지 않고 최소 본문({@link NaverResultsCollector#minimal})을 <b>한 번</b> 보내고, 그것도 400이면
 * {@code GAVE_UP}. 503·504·그 밖의 오류는 4·8·16·32초 간격으로 다시 시도하고 {@value #MAX_SUBMIT_FAILURES}번째 실패에서 {@code GAVE_UP}이다.
 * 다음 시도 시각 전의 조회는 아무것도 하지 않는다. 반복되는 실패 로그는 처음만 WARN, 그다음은 DEBUG다.</li>
 * <li><b>GAVE_UP</b>: ERROR 로그와 운영자 알림({@link AiJobFailureNotifier}, code {@value #GAVE_UP_CODE})을 작업당 한 번 남긴다. AI 작업은 대기
 * 시간이 지나 {@code WAIT_EXPIRED}로 끝나고, 그때 작업 조회가 운영자 알림을 한 번 더 남긴다.</li>
 * <li><b>COMPLETED</b>: 보관소에 넣기 전에 AI 결과에 {@code oneLiner}와 {@code priceStats}(분류된 세부 카테고리의 가격 참고 통계,
 * {@link CategoryPriceStatsResponse} 모양, 없거나 조회할 수 없으면 {@code null})를 한 번 붙인다. 기록이 이미 없으면(동시 조회가 먼저 끝내 버려질
 * 결과) 아무것도 붙이지 않는다.</li>
 * <li>어떤 예외({@link Error} 포함)로 끝나도 단계가 {@code IN_PROGRESS}로 남지 않는다.</li>
 * <li>로그에 한 줄 소개·검색어를 남기지 않는다. 스레드풀 작업은 시작시킨 조회 요청의 requestId를 {@code X-Request-Id}·로그(MDC)에 쓴다.</li>
 * </ul>
 */
@Component
@EnableConfigurationProperties(IdeaAnalysisProperties.class)
class IdeaAnalysisProgressHandler implements AiJobProgressHandler {

	private static final Logger logger = LoggerFactory.getLogger(IdeaAnalysisProgressHandler.class);

	/** AI 서버 경로({@code /ai/v1/idea-analyses/{jobId}/naver-results}). 사용자 입력이 아닌 상수다. */
	static final String NAVER_RESULTS_PATH = "/naver-results";

	/** 일시 오류로 제출이 이 횟수만큼 실패하면 그만둔다. */
	static final int MAX_SUBMIT_FAILURES = 5;

	/** 첫 실패 뒤 다음 시도까지 기다리는 시간. 실패할 때마다 두 배로 늘리고 {@link #MAX_RETRY_DELAY}를 넘지 않는다. */
	static final Duration FIRST_RETRY_DELAY = Duration.ofSeconds(4);

	static final Duration MAX_RETRY_DELAY = Duration.ofSeconds(60);

	/** 그만둔 작업의 운영자 알림 code. AI 서버의 오류 code가 아니라 backend가 정한 값이다. */
	static final String GAVE_UP_CODE = "NAVER_RESULTS_NOT_SUBMITTED";

	private static final String MDC_REQUEST_ID = "requestId";

	private static final String JOB_NOT_WAITING = "JOB_NOT_WAITING";

	private static final String JOB_EXPIRED = "JOB_EXPIRED";

	private static final String JOB_NOT_FOUND = "JOB_NOT_FOUND";

	/** 기록 없는 작업의 WARN을 한 번만 남기려고 기억하는 수의 상한. 넘으면 비운다(로그가 다시 남을 뿐이다). */
	private static final int MAX_WARNED_MISSING = 10_000;

	private final IdeaAnalysisRecords records;

	private final NaverResultsCollector collector;

	private final AiServerClient client;

	private final CategoryPriceStatService priceStats;

	private final JsonMapper jsonMapper;

	private final AiJobFailureNotifier notifier;

	private final Clock clock;

	private final ThreadPoolExecutor executor;

	private final Set<String> warnedMissing = ConcurrentHashMap.newKeySet();

	IdeaAnalysisProgressHandler(IdeaAnalysisRecords records, NaverResultsCollector collector, AiServerClient client,
			CategoryPriceStatService priceStats, JsonMapper jsonMapper, AiJobFailureNotifier notifier, Clock clock,
			IdeaAnalysisProperties properties) {
		this.records = records;
		this.collector = collector;
		this.client = client;
		this.priceStats = priceStats;
		this.jsonMapper = jsonMapper;
		this.notifier = notifier;
		this.clock = clock;
		// 스프링 Executor 빈으로 내지 않는다(Executor 빈이 생기면 Spring Boot 기본 작업 실행기가 꺼진다). 큐가 차면 거절해 조회 요청이 기다리지 않게 한다.
		this.executor = new ThreadPoolExecutor(properties.workerThreads(), properties.workerThreads(), 0L,
				TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(properties.workerQueueCapacity()),
				new NamedThreadFactory(), new ThreadPoolExecutor.AbortPolicy());
	}

	@PreDestroy
	void shutdown() {
		this.executor.shutdownNow();
	}

	/** 맡긴 네이버 단계가 모두 끝났는지(대기열과 실행 중이 모두 비었는지). 테스트용이다. */
	boolean isIdle() {
		return this.executor.getQueue().isEmpty() && this.executor.getActiveCount() == 0;
	}

	@Override
	public String type() {
		return IdeaAnalysisService.TYPE;
	}

	@Override
	public AiJob beforeStore(StoredAiJob stored, AiJob ai) {
		if (ai.status() != AiJobStatus.COMPLETED || ai.result() == null || !ai.result().isObject()) {
			return ai;
		}
		Optional<JobRecord> record = this.records.find(stored.jobId());
		if (record.isEmpty()) {
			// 같은 작업의 다른 조회가 먼저 완료를 보관하고 기록을 지웠다. 이 결과는 보관소가 버리므로 DB를 부르지 않는다.
			return ai;
		}
		ObjectNode result = (ObjectNode) ai.result().deepCopy();
		result.put("oneLiner", record.get().oneLiner());
		result.set("priceStats", priceStats(stored.jobId(), result.get("category")));
		return new AiJob(ai.jobId(), ai.type(), ai.status(), ai.traceId(), ai.attempts(), result, ai.error());
	}

	@Override
	public void afterStore(StoredAiJob updated, AiJob ai, String requestId) {
		if (!updated.isActive()) {
			// 결과에 한 줄 소개를 붙였거나(COMPLETED) 실패했다. 더 쓸 일이 없다.
			forget(updated.jobId());
			return;
		}
		if (updated.status() == AiJobStatus.WAITING && ai.status() == AiJobStatus.WAITING) {
			startNaverStage(updated, ai.result(), requestId);
		}
	}

	@Override
	public void onRemoved(String jobId) {
		forget(jobId);
	}

	private void forget(String jobId) {
		this.records.remove(jobId);
		this.warnedMissing.remove(jobId);
	}

	private void startNaverStage(StoredAiJob job, JsonNode phaseOne, String requestId) {
		Optional<JobRecord> found = this.records.find(job.jobId());
		if (found.isEmpty()) {
			// 기록은 접수 때만 만든다. 지워진 기록을 되살리면 네이버 단계를 한 번 더 하게 된다.
			if (this.warnedMissing.size() > MAX_WARNED_MISSING) {
				this.warnedMissing.clear();
			}
			if (this.warnedMissing.add(job.jobId())) {
				logger.warn("idea analysis is WAITING but has no record; naver stage not started: jobId={} requestId={}",
						job.jobId(), requestId);
			}
			return;
		}
		JobRecord record = found.get();
		if (!record.tryStart(this.clock.instant())) {
			return;
		}
		try {
			this.executor.execute(() -> runNaverStage(job, record, phaseOne, requestId));
		}
		catch (RejectedExecutionException ex) {
			record.release();
			logger.warn("idea analysis naver stage rejected (worker queue full); will retry on the next poll: jobId={} requestId={}",
					job.jobId(), requestId);
		}
	}

	private void runNaverStage(StoredAiJob job, JobRecord record, JsonNode phaseOne, String requestId) {
		MDC.put(MDC_REQUEST_ID, requestId);
		try {
			NaverResults body = record.preparedBody();
			if (body == null) {
				body = collect(job, record, phaseOne, requestId);
				if (body == null) {
					return;
				}
			}
			submit(job, record, body, phaseOne, requestId);
		}
		finally {
			try {
				if (record.stage() == IdeaAnalysisRecords.NaverStage.IN_PROGRESS) {
					// 위에서 처리하지 못한 예외(Error 포함)로 끝났다. 한 번의 실패로 세고 간격을 두어 다시 하거나 그만둔다.
					retryOrGiveUp(job, record, "UNEXPECTED_ERROR", requestId);
				}
			}
			finally {
				if (record.stage() == IdeaAnalysisRecords.NaverStage.IN_PROGRESS) {
					record.retryAt(this.clock.instant().plus(MAX_RETRY_DELAY));
				}
				MDC.remove(MDC_REQUEST_ID);
			}
		}
	}

	/**
	 * 본문을 만들어 기록에 남긴다. 만들 수 없으면 {@code null}이고 그 전에 단계를 끝낸다.
	 */
	private NaverResults collect(StoredAiJob job, JobRecord record, JsonNode phaseOne, String requestId) {
		NaverResults body;
		boolean minimal = false;
		try {
			body = this.collector.collect(phaseOne, requestId);
		}
		catch (IllegalArgumentException ex) {
			// 쓸 요소가 없다. 같은 1차 결과로는 늘 같으므로 다시 하지 않는다. elements 그룹은 항목이 1개 이상이어야 해 최소 본문도 만들 수 없다.
			giveUp(job, record, "phase one result has no usable elements", requestId);
			return null;
		}
		catch (RuntimeException ex) {
			// 단계별로 격리했으므로 정상이면 오지 않는다. 같은 입력이면 같은 오류가 날 수 있어 다시 수집하지 않고 최소 본문을 보낸다.
			logger.error("idea analysis naver collection failed unexpectedly; sending the minimal body: jobId={} requestId={} reason={}",
					job.jobId(), requestId, ex.getClass().getSimpleName());
			body = minimalOrNull(phaseOne);
			minimal = true;
			if (body == null) {
				giveUp(job, record, "minimal body cannot be built", requestId);
				return null;
			}
		}
		record.keepBody(body, minimal);
		return body;
	}

	private void submit(StoredAiJob job, JobRecord record, NaverResults body, JsonNode phaseOne, String requestId) {
		String jobId = job.jobId();
		try {
			this.client.sendToJob(IdeaAnalysisService.AI_PATH, jobId, NAVER_RESULTS_PATH, body, requestId);
			record.markSubmitted();
			logger.info("idea analysis naver results submitted: jobId={} requestId={} minimal={}", jobId, requestId,
					record.isMinimalBody());
		}
		catch (ForwardedErrorException ex) {
			int status = ex.getStatus().value();
			String code = ex.getCode();
			if (status == 409 && JOB_NOT_WAITING.equals(code)) {
				// 이미 받았거나(앞 제출의 응답이 늦어 실패로 본 경우 등) 끝난 작업이다. 다시 보낼 것이 없다.
				record.markSubmitted();
				logger.info("AI already left WAITING; naver results not needed: jobId={} requestId={}", jobId, requestId);
			}
			else if ((status == 409 && JOB_EXPIRED.equals(code)) || (status == 404 && JOB_NOT_FOUND.equals(code))) {
				// 다음 AI 조회가 FAILED(WAIT_EXPIRED)나 404를 가져와 작업을 끝낸다.
				record.markSubmitted();
				logger.warn("AI no longer waits for naver results: jobId={} requestId={} status={} code={}", jobId,
						requestId, status, code);
			}
			else if (status == 400) {
				rejected(job, record, phaseOne, ex, requestId);
			}
			else {
				retryOrGiveUp(job, record, code, requestId);
			}
		}
		catch (BusinessException ex) {
			// 503 AI_UNAVAILABLE·504 AI_TIMEOUT(원인은 클라이언트가 WARN으로 남겼다). 시간 초과는 AI가 받았을 수 있으나 다시 보내면 409로 끝난다.
			retryOrGiveUp(job, record, ex.getErrorCode().name(), requestId);
		}
	}

	/**
	 * AI가 본문을 400으로 거절했다(backend 요청 버그). 같은 본문은 다시 보내도 같으므로 보내지 않는다. 정상 본문이었으면 최소 본문을 한 번 보내 AI가
	 * 고정 문장으로 끝내게 하고, 최소 본문도 거절되면 그만둔다.
	 */
	private void rejected(StoredAiJob job, JobRecord record, JsonNode phaseOne, ForwardedErrorException ex,
			String requestId) {
		if (record.isMinimalBody()) {
			giveUp(job, record, "AI rejected the minimal body (code " + ex.getCode() + ")", requestId);
			return;
		}
		logger.error("AI rejected naver results (backend request bug); sending the minimal body once: jobId={} requestId={} code={} aiMessage={} aiDetails={}",
				job.jobId(), requestId, ex.getCode(), ex.getMessage(), ex.getDetails());
		NaverResults minimal = minimalOrNull(phaseOne);
		if (minimal == null) {
			giveUp(job, record, "minimal body cannot be built", requestId);
			return;
		}
		record.keepBody(minimal, true);
		submit(job, record, minimal, phaseOne, requestId);
	}

	/**
	 * 일시 오류 하나를 센다. {@value #MAX_SUBMIT_FAILURES}번째면 그만두고, 아니면 간격({@link #retryDelay})을 두고 다음 조회 때 다시 한다. 만든
	 * 본문은 기록에 남아 있다.
	 */
	private void retryOrGiveUp(StoredAiJob job, JobRecord record, String code, String requestId) {
		int failures = record.countFailure();
		if (failures >= MAX_SUBMIT_FAILURES) {
			giveUp(job, record, "submission failed " + failures + " times (last code " + code + ")", requestId);
			return;
		}
		Duration delay = retryDelay(failures);
		record.retryAt(this.clock.instant().plus(delay));
		if (failures == 1) {
			logger.warn("could not submit naver results; will retry: jobId={} requestId={} code={} failures={} retryAfter={}",
					job.jobId(), requestId, code, failures, delay);
		}
		else {
			logger.debug("could not submit naver results; will retry: jobId={} requestId={} code={} failures={} retryAfter={}",
					job.jobId(), requestId, code, failures, delay);
		}
	}

	/** {@code failures}번째 실패 뒤 기다릴 시간: 4초부터 두 배씩, 60초를 넘지 않는다(4·8·16·32·60…). */
	static Duration retryDelay(int failures) {
		long seconds = FIRST_RETRY_DELAY.toSeconds() << Math.min(Math.max(failures - 1, 0), 10);
		return Duration.ofSeconds(Math.min(seconds, MAX_RETRY_DELAY.toSeconds()));
	}

	private void giveUp(StoredAiJob job, JobRecord record, String reason, String requestId) {
		if (!record.giveUp()) {
			return;
		}
		logger.error("idea analysis naver stage gave up; the AI job will end as WAIT_EXPIRED: jobId={} requestId={} reason={}",
				job.jobId(), requestId, reason);
		AiJobFailure failure = new AiJobFailure(job.jobId(), job.traceId(), job.type(), GAVE_UP_CODE,
				record.failedAttempts(), this.clock.instant(), requestId);
		try {
			this.notifier.notifyFailed(failure);
		}
		catch (RuntimeException ex) {
			logger.error("failed to notify the given-up naver stage: jobId={} requestId={} reason={}", job.jobId(),
					requestId, ex.getClass().getSimpleName());
		}
	}

	private NaverResults minimalOrNull(JsonNode phaseOne) {
		try {
			return this.collector.minimal(phaseOne);
		}
		catch (RuntimeException ex) {
			return null;
		}
	}

	/**
	 * 분류된 세부 카테고리의 가격 참고 통계(카테고리 가격 통계 API와 같은 계산·모양, 100g당). 카테고리가 없거나 세부 카테고리가 아니거나 조회에
	 * 실패하면 {@code null}이다. 결과를 망치지 않도록 오류를 전달하지 않는다.
	 */
	private JsonNode priceStats(String jobId, JsonNode category) {
		JsonNode id = (category != null && category.isObject()) ? category.get("id") : null;
		if (id == null || !id.isInt()) {
			return NullNode.getInstance();
		}
		try {
			CategoryPriceStatsResponse stats = this.priceStats.get(Integer.toString(id.intValue()));
			return this.jsonMapper.valueToTree(stats);
		}
		catch (BusinessException ex) {
			logger.warn("price stats not attached to the idea analysis: jobId={} code={}", jobId,
					ex.getErrorCode().name());
		}
		catch (RuntimeException ex) {
			logger.warn("price stats not attached to the idea analysis: jobId={} reason={}", jobId,
					ex.getClass().getSimpleName());
		}
		return NullNode.getInstance();
	}

	/** 스레드 이름으로 로그에서 네이버 단계를 찾을 수 있게 한다. 서버 종료를 막지 않도록 데몬 스레드다. */
	private static final class NamedThreadFactory implements ThreadFactory {

		private final AtomicInteger sequence = new AtomicInteger();

		@Override
		public Thread newThread(Runnable runnable) {
			Thread thread = new Thread(runnable, "idea-naver-" + this.sequence.incrementAndGet());
			thread.setDaemon(true);
			return thread;
		}

	}

}
