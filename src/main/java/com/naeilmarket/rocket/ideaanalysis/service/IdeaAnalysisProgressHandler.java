package com.naeilmarket.rocket.ideaanalysis.service;

import java.util.concurrent.ArrayBlockingQueue;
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
 * <li><b>WAITING</b>(AI가 분류·요소 분해를 끝내고 네이버 결과를 기다림): 네이버 단계를 아직 시작하지 않았으면 전용 스레드풀에 "네이버 조회 →
 * {@code naver-results} 제출"을 한 번만 맡기고 조회 요청은 바로 돌아간다. 같은 작업의 동시 조회는 기록의 단계를 원자적으로 바꿔 한 번만 시작한다.
 * 스레드풀이 가득 차 거절되면 되돌리고 다음 조회 때 다시 한다.</li>
 * <li><b>제출 결과</b>: 202·409 {@code JOB_NOT_WAITING}은 제출 완료. 409 {@code JOB_EXPIRED}·404는 다음 AI 조회가 실패(WAIT_EXPIRED)나 404를
 * 가져오므로 제출 완료로 두고 WARN. AI 연결 실패(503·504)·400과 그 밖의 오류는 만든 본문을 남기고 되돌려, 다음 조회 때 네이버를 다시 부르지 않고 제출만
 * 다시 한다(400은 backend 요청 버그라 ERROR).</li>
 * <li><b>COMPLETED</b>: 보관소에 넣기 전에 AI 결과에 {@code oneLiner}(접수 때 기억한 값)와 {@code priceStats}(분류된 세부 카테고리의 가격 참고 통계,
 * {@link CategoryPriceStatsResponse} 모양, 없거나 조회할 수 없으면 {@code null})를 한 번 붙인다. 끝난 작업은 보관소가 다시 바꾸지 않으므로 조회마다
 * 값이 바뀌지 않고 DB를 다시 부르지 않는다.</li>
 * <li>로그에 한 줄 소개·검색어를 남기지 않는다. 스레드풀 작업은 시작시킨 조회 요청의 requestId를 {@code X-Request-Id}·로그(MDC)에 쓴다.</li>
 * </ul>
 */
@Component
@EnableConfigurationProperties(IdeaAnalysisProperties.class)
class IdeaAnalysisProgressHandler implements AiJobProgressHandler {

	private static final Logger logger = LoggerFactory.getLogger(IdeaAnalysisProgressHandler.class);

	/** AI 서버 경로({@code /ai/v1/idea-analyses/{jobId}/naver-results}). 사용자 입력이 아닌 상수다. */
	static final String NAVER_RESULTS_PATH = "/naver-results";

	private static final String MDC_REQUEST_ID = "requestId";

	private static final String JOB_NOT_WAITING = "JOB_NOT_WAITING";

	private static final String JOB_EXPIRED = "JOB_EXPIRED";

	private static final String JOB_NOT_FOUND = "JOB_NOT_FOUND";

	private final IdeaAnalysisRecords records;

	private final NaverResultsCollector collector;

	private final AiServerClient client;

	private final CategoryPriceStatService priceStats;

	private final JsonMapper jsonMapper;

	private final ThreadPoolExecutor executor;

	IdeaAnalysisProgressHandler(IdeaAnalysisRecords records, NaverResultsCollector collector, AiServerClient client,
			CategoryPriceStatService priceStats, JsonMapper jsonMapper, IdeaAnalysisProperties properties) {
		this.records = records;
		this.collector = collector;
		this.client = client;
		this.priceStats = priceStats;
		this.jsonMapper = jsonMapper;
		// 스프링 Executor 빈으로 내지 않는다(Executor 빈이 생기면 Spring Boot 기본 작업 실행기가 꺼진다). 큐가 차면 거절해 조회 요청이 기다리지 않게 한다.
		this.executor = new ThreadPoolExecutor(properties.workerThreads(), properties.workerThreads(), 0L,
				TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(properties.workerQueueCapacity()),
				new NamedThreadFactory(), new ThreadPoolExecutor.AbortPolicy());
	}

	@PreDestroy
	void shutdown() {
		this.executor.shutdownNow();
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
		ObjectNode result = (ObjectNode) ai.result().deepCopy();
		String oneLiner = this.records.find(stored.jobId()).map(JobRecord::oneLiner).orElse(null);
		if (oneLiner == null) {
			logger.warn("idea analysis completed without a remembered oneLiner: jobId={}", stored.jobId());
		}
		result.put("oneLiner", oneLiner);
		result.set("priceStats", priceStats(stored.jobId(), result.get("category")));
		return new AiJob(ai.jobId(), ai.type(), ai.status(), ai.traceId(), ai.attempts(), result, ai.error());
	}

	@Override
	public void afterStore(StoredAiJob updated, AiJob ai, String requestId) {
		if (!updated.isActive()) {
			// 결과에 한 줄 소개를 붙였거나(COMPLETED) 실패했다. 더 쓸 일이 없다.
			this.records.remove(updated.jobId());
			return;
		}
		if (updated.status() == AiJobStatus.WAITING && ai.status() == AiJobStatus.WAITING) {
			startNaverStage(updated.jobId(), ai.result(), requestId);
		}
	}

	private void startNaverStage(String jobId, JsonNode phaseOne, String requestId) {
		JobRecord record = this.records.findOrCreate(jobId);
		if (!record.tryStart()) {
			return;
		}
		NaverResults prepared = record.preparedBody();
		try {
			this.executor.execute(() -> runNaverStage(jobId, record, prepared, phaseOne, requestId));
		}
		catch (RejectedExecutionException ex) {
			record.retryLater(prepared);
			logger.warn("idea analysis naver stage rejected (worker queue full); will retry on the next poll: jobId={} requestId={}",
					jobId, requestId);
		}
	}

	private void runNaverStage(String jobId, JobRecord record, NaverResults prepared, JsonNode phaseOne,
			String requestId) {
		MDC.put(MDC_REQUEST_ID, requestId);
		NaverResults body = prepared;
		try {
			if (body == null) {
				body = this.collector.collect(phaseOne, requestId);
			}
			submit(jobId, record, body, requestId);
		}
		catch (RuntimeException ex) {
			// 1차 결과가 계약과 다르거나(쓸 요소 없음) 예상하지 못한 오류. 다음 조회 때 다시 한다(AI 대기 시간이 지나면 작업이 실패로 끝난다).
			record.retryLater(body);
			logger.error("idea analysis naver stage failed; will retry on the next poll: jobId={} requestId={} reason={}",
					jobId, requestId, ex.getClass().getSimpleName());
		}
		finally {
			MDC.remove(MDC_REQUEST_ID);
		}
	}

	private void submit(String jobId, JobRecord record, NaverResults body, String requestId) {
		try {
			this.client.sendToJob(IdeaAnalysisService.AI_PATH, jobId, NAVER_RESULTS_PATH, body, requestId);
			record.markSubmitted();
			logger.info("idea analysis naver results submitted: jobId={} requestId={}", jobId, requestId);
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
				record.retryLater(body);
				logger.error("AI rejected naver results (backend request bug); will resubmit on the next poll: jobId={} requestId={} code={} aiMessage={} aiDetails={}",
						jobId, requestId, code, ex.getMessage(), ex.getDetails());
			}
			else {
				record.retryLater(body);
				logger.warn("AI did not accept naver results; will resubmit on the next poll: jobId={} requestId={} status={} code={}",
						jobId, requestId, status, code);
			}
		}
		catch (BusinessException ex) {
			// 503 AI_UNAVAILABLE·504 AI_TIMEOUT(원인은 클라이언트가 WARN으로 남겼다). 시간 초과는 AI가 받았을 수 있으나 다시 보내면 409로 끝난다.
			record.retryLater(body);
			logger.warn("could not submit naver results; will resubmit on the next poll: jobId={} requestId={} code={}",
					jobId, requestId, ex.getErrorCode().name());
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
