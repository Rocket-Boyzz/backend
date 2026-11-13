package com.naeilmarket.rocket.insight.service;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

import com.naeilmarket.rocket.ai.client.AiJobAccepted;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.client.AiServerClient;
import com.naeilmarket.rocket.ai.job.service.AiJobLog;
import com.naeilmarket.rocket.ai.job.service.AiJobService;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.error.ForwardedErrorException;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse;
import com.naeilmarket.rocket.dashboard.service.KstDateRange;
import com.naeilmarket.rocket.dashboard.service.ProductMetricsService;
import com.naeilmarket.rocket.dashboard.service.RequestedPeriod;
import com.naeilmarket.rocket.insight.dto.AiInsightInput;
import com.naeilmarket.rocket.insight.dto.InsightAcceptedResponse;
import com.naeilmarket.rocket.insight.persistence.AiInsight;
import com.naeilmarket.rocket.insight.persistence.AiInsightRepository;
import com.naeilmarket.rocket.product.entity.Product;
import com.naeilmarket.rocket.product.persistence.ProductRepository;

/**
 * 자사 상품의 AI 인사이트 접수(API 명세서 §11, 공통 ADR-040·043, docs/adr/2026-11-04-insight-jobs.md).
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>확인 순서(대시보드와 같다): 기업 아님 403 {@code FORBIDDEN}(경로 규칙이 먼저 거른다) → 상품 없음 404 {@code PRODUCT_NOT_FOUND} → 다른 기업
 * 상품·기업과 연결되지 않은 기존 상품 403 {@code FORBIDDEN_COMPANY} → 기간 형식·순서 400 {@code INVALID_RANGE} → 고른 기간에 고유 조회자
 * 0명 422 {@code NO_DATA} → 같은 날 완료 결과 재사용 → 진행 중 중복 확인 → AI 접수. <b>권한 확인은 AI 서버를 부르기 전에, 재사용보다 먼저
 * 끝낸다.</b> 상품 상태로 막지 않는다(내린 상품도 소유 기업은 접수할 수 있다).</li>
 * <li><b>같은 날 재사용</b>(ROC-203, 공통 ADR-053, docs/adr/2026-11-05-insight-result-reuse.md): 같은 키(아래 중복 방지 키와 같다)로 오늘(KST)
 * 접수해 DB {@code "aiInsight"}에 저장된 완료 결과가 있으면 AI를 부르지 않고 그 jobId를 202 {@code COMPLETED}로 준다. 진행 중 작업을 갱신했더니
 * 방금 끝났으면 저장된 결과를 다시 찾아 쓴다. 날짜는 접수 시각 기준이라 KST 자정이 지나면 새로 만든다. 결과는 작업이 COMPLETED가 된 것을 처음 본
 * 갱신이 저장한다({@link InsightResultHandler}). 접수할 때 그 작업의 상품·기간을 {@link InsightJobTargets}에 기억해 둔다.</li>
 * <li>기간은 대시보드와 같은 규칙({@link RequestedPeriod})으로 정규화한다(생략하면 운영 기간). AI에는 정규화한 {@code from}·{@code to}와
 * 상품 ID, {@code unit=week}(인사이트는 항상 주 단위, ADR-040), AI 입력 {@code input}을 보낸다(ROC-187, push 방식, ai#67). 기업·소비자 ID와
 * 상품명은 보내지 않는다.</li>
 * <li>{@code input}은 대시보드와 같은 계산({@link ProductMetricsService#metrics}, {@code unit=week}, 한 번의 REPEATABLE READ
 * 트랜잭션)을 <b>접수 한 번에 한 번만</b> 부르고 그 결과로 {@link AiInsightInputMapper}가 만든다. 같은 결과로 NO_DATA도 판단한다(고유 조회자
 * {@code core.uniqueViewers} 0명, 운영 기간과 겹치는 부분만 센다). 중복 접수로 진행 중 작업을 돌려줄 때도 이 계산은 한다(중복 확인이 이 계산 뒤라서, 허용).
 * {@code input.range}는 대시보드 응답 {@code range}(운영 기간과 겹치는 기간)이고, 최상위 {@code from}·{@code to}와 중복 방지 키는 정규화한 요청
 * 기간 그대로다. 소표본은 거절하지 않는다(ADR-039).</li>
 * <li>중복 방지 키는 (기업 ID, 상품 ID, 정규화한 from, to)다(요청 기간 그대로라, 운영 기간 밖으로 넓힌 같은 결과는 다른 키다). 같은
 * 키의 {@code CREATED}·{@code RUNNING} 작업이 있으면 돌려주기 전에 AI에 한 번 물어 갱신하고({@link AiJobService#refresh}, 작업 조회와 같은
 * 규칙·FAILED 알림 한 번), 아직 진행 중이면 AI 접수를 부르지 않고 그 작업의 jobId를 202로 준다. 갱신 뒤 끝났거나 AI가 작업을 모르면(404) 중복으로
 * 보지 않고 새 작업을 만든다(오늘 접수해 COMPLETED가 된 작업은 위 재사용으로 그 결과를 준다). AI 조회가 그 밖의 이유로 실패하면 오류를 전달하지 않고 보관된 작업을 그대로 돌려준다. 끝난 작업이나 보관 기간이 지난
 * 작업도 중복으로 보지 않는다. <b>잠금은 키별이다.</b> 같은 키의 접수만 서로 기다리고(중복 확인·AI 조회·AI 접수·보관이 한 잠금 안이라 동시에 와도 AI
 * 접수를 한 번만 부른다), 다른 키의 접수는 느린 AI를 기다리지 않는다. 키를 쓰는 접수가 없어지면 맵에서 지워 쌓이지 않는다.</li>
 * <li>AI 접수가 실패하면 보관소에 아무것도 남기지 않는다. AI의 오류는 그대로 전달하되(상태·code·message·details), 400 {@code INVALID_INPUT}은
 * backend가 AI에 보낸 요청이 잘못된 것이므로 500 {@code INTERNAL_ERROR}로 바꾸고 AI 원문은 ERROR 로그에만 남긴다.</li>
 * <li>보관소가 진행 중 작업만으로 꽉 찼으면 AI를 부르기 전에 503 {@code AI_UNAVAILABLE}로 거절한다.</li>
 * <li>보관한 직후 {@code AI_JOB_ACCEPTED}, 진행 중 작업을 돌려줄 때 {@code AI_JOB_REUSED}를 jobId·requestId와 함께 남긴다({@link AiJobLog},
 * ROC-118).</li>
 * <li>DB 연결을 AI 호출·잠금 대기 동안 잡지 않는다(이 서비스에는 트랜잭션이 없다. 지표 계산은 {@link ProductMetricsService}가 자기 트랜잭션 안에서 끝내고
 * 돌아온 뒤에 잠금·AI 호출을 한다. 재사용 조회는 잠금 안의 짧은 자동 커밋 쿼리 한 번이다).</li>
 * </ul>
 */
@Service
public class InsightService {

	/** 작업 종류. AI 서버가 접수 응답으로 주는 {@code type}과 같다. */
	static final String TYPE = "insight";

	/** 인사이트 접수 API 경로({@code /ai/v1} 뒤). 사용자 입력이 아닌 상수다. */
	private static final String AI_PATH = "/insights";

	/** 인사이트는 항상 주 단위다(공통 ADR-040). */
	private static final String UNIT = "week";

	private static final String STATUS_URL_PREFIX = "/api/v1/ai-jobs/";

	/** 경로에 쓸 수 있는 jobId. {@code AiServerClient#getJob}이 받는 모양과 같다. 이 밖의 값은 보관하지 않는다. */
	private static final Pattern JOB_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

	private static final String AI_INVALID_INPUT = "INVALID_INPUT";

	private static final Logger logger = LoggerFactory.getLogger(InsightService.class);

	private final ProductRepository products;

	private final ProductMetricsService dashboard;

	private final AiInsightInputMapper inputMapper;

	private final Clock clock;

	private final AiJobStore store;

	private final AiServerClient client;

	private final AiJobService jobs;

	private final AiInsightRepository results;

	private final InsightJobTargets targets;

	private final InsightResultHandler resultHandler;

	/** 접수 중인 중복 방지 키 → 그 키의 잠금. 키를 쓰는 접수가 없어지면 지운다(쌓이지 않는다). */
	private final ConcurrentHashMap<String, KeyLock> keyLocks = new ConcurrentHashMap<>();

	public InsightService(ProductRepository products, ProductMetricsService dashboard, AiInsightInputMapper inputMapper,
			Clock clock, AiJobStore store, AiServerClient client, AiJobService jobs, AiInsightRepository results,
			InsightJobTargets targets, InsightResultHandler resultHandler) {
		this.products = products;
		this.dashboard = dashboard;
		this.inputMapper = inputMapper;
		this.clock = clock;
		this.store = store;
		this.client = client;
		this.jobs = jobs;
		this.results = results;
		this.targets = targets;
		this.resultHandler = resultHandler;
	}

	/**
	 * 인사이트를 접수한다. 같은 기업·상품·기간의 진행 중 작업이 있으면 그 작업을 돌려준다.
	 * @param body 요청 본문 JSON 그대로({@code {from, to}}, 둘 다 선택). 본문이 없으면 {@code null}. 소유 확인 뒤에 검사한다
	 * @param requestId 이 요청의 requestId. AI 호출의 {@code X-Request-Id}로 넘긴다(MDC는 요청 스레드에서만 있다)
	 * @throws BusinessException 401 {@code UNAUTHORIZED}, 403 {@code FORBIDDEN}, 404 {@code PRODUCT_NOT_FOUND}, 403
	 * {@code FORBIDDEN_COMPANY}, 400 {@code INVALID_INPUT}(본문이 객체가 아님), 400 {@code INVALID_RANGE}, 422 {@code NO_DATA},
	 * 503 {@code AI_UNAVAILABLE}, 504 {@code AI_TIMEOUT}, 500 {@code INTERNAL_ERROR}(AI가 요청을 INVALID_INPUT으로 거절)
	 * @throws ForwardedErrorException AI가 공통 오류 형식으로 준 그 밖의 오류(503 {@code AI_BUDGET_EXCEEDED} 등)
	 */
	public InsightAcceptedResponse submit(AuthenticatedAccount account, UUID productId, JsonNode body,
			String requestId) {
		Ownership.requireCompany(account);
		Product product = this.products.findById(productId)
			.orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_NOT_FOUND));
		// 기존 상품은 companyId가 NULL이라 여기서 FORBIDDEN_COMPANY로 거부된다.
		UUID companyId = Ownership.requireOwnedBy(account, product.getCompanyId());

		KstDateRange operating = KstDateRange.operatingPeriod(product.getListedAt(), product.getHiddenAt(),
				this.clock.instant());
		KstDateRange period = RequestedPeriod.resolve(text(body, "from"), text(body, "to"), operating);
		AiInsightInput input = buildInput(account, product, period);

		String key = dedupeKey(companyId, product.getId(), period);
		KeyLock keyLock = acquire(key);
		try {
			Optional<InsightAcceptedResponse> today = reuseTodaysResult(companyId, product.getId(), period, key,
					requestId);
			if (today.isPresent()) {
				return today.get();
			}
			Optional<StoredAiJob> active = this.store.findActive(key);
			if (active.isPresent()) {
				Optional<StoredAiJob> reusable = reuseIfStillActive(active.get(), requestId);
				if (reusable.isPresent()) {
					AiJobLog.reused(reusable.get(), requestId);
					return response(reusable.get());
				}
				// 갱신으로 방금 COMPLETED가 됐으면 오늘 접수한 작업일 때 그 결과를 쓴다.
				today = reuseTodaysResult(companyId, product.getId(), period, key, requestId);
				if (today.isPresent()) {
					return today.get();
				}
			}
			if (!this.store.hasRoom()) {
				logger.warn("AI job store is full of unfinished jobs; rejected the insight request: requestId={} size={}",
						requestId, this.store.size());
				throw new BusinessException(ErrorCode.AI_UNAVAILABLE, AiJobStore.CAPACITY_MESSAGE, Map.of());
			}
			AiJobAccepted accepted = submitToAi(product.getId(), period, input, requestId);
			StoredAiJob stored = this.store.add(accepted.jobId(), TYPE, companyId, key, accepted.status())
				.orElseThrow(() -> {
					// 이미 보관 중인 작업의 ID와 같다. 덮어쓰면 다른 작업(다른 기업 것일 수 있음)이 바뀌므로 보관하지 않는다.
					logger.warn("AI accepted the insight request with a jobId that is already stored; rejected it: requestId={}",
							requestId);
					return new BusinessException(ErrorCode.AI_UNAVAILABLE);
				});
			this.targets.add(stored.jobId(), product.getId(), period);
			AiJobLog.accepted(stored, requestId);
			return response(stored);
		}
		finally {
			release(key, keyLock);
		}
	}

	/**
	 * 같은 기업·상품·기간을 오늘(KST) 접수해 완료된 결과가 있으면 AI를 부르지 않고 그 작업을 202 {@code COMPLETED}로 준다(ROC-203, 공통
	 * ADR-053). 날짜는 접수 시각 기준이라 KST 자정이 지나면 같은 기간이라도 새로 만든다.
	 * <ol>
	 * <li>DB에 저장된 행을 먼저 찾는다(서버 재시작·보관 기간 경과 뒤에도 남는다).</li>
	 * <li>없으면 메모리에 같은 키로 오늘 접수해 {@code COMPLETED}가 된 작업을 찾는다. 조회 갱신이 메모리를 바꾼 뒤 저장하기 전이거나, 그 저장이
	 * 실패했을 수 있다. 이 키 잠금 안에서 저장을 다시 하고(실패해도 메모리 결과로 재사용한다) 그 작업을 준다. 이것이 없으면 그 틈에 들어온 재접수가
	 * AI를 다시 부른다.</li>
	 * </ol>
	 * DB 조회가 실패하면 재사용을 건너뛰고 기존 경로(진행 중 중복 → AI 접수)로 간다. 재사용은 비용 절감이지 접수의 조건이 아니다.
	 */
	private Optional<InsightAcceptedResponse> reuseTodaysResult(UUID companyId, UUID productId, KstDateRange period,
			String key, String requestId) {
		LocalDate today = KstDateRange.kstDate(this.clock.instant());
		Optional<String> jobId;
		try {
			jobId = this.results.findRequestedOn(companyId, productId, period.from(), period.to(), today)
				.map(AiInsight::jobId);
		}
		catch (DataAccessException ex) {
			logger.warn("could not look up the stored insight result; skipping reuse: requestId={} reason={}",
					requestId, ex.getClass().getSimpleName());
			jobId = Optional.empty();
		}
		if (jobId.isEmpty()) {
			jobId = this.store.findLatestCompleted(key)
				.filter((job) -> job.result() != null && KstDateRange.kstDate(job.createdAt()).equals(today))
				.map((job) -> {
					saveQuietly(job, productId, period, requestId);
					return job.jobId();
				});
		}
		return jobId.map((reused) -> {
			AiJobLog.reusedCompleted(reused, TYPE, requestId);
			return new InsightAcceptedResponse(reused, TYPE, AiJobStatus.COMPLETED, STATUS_URL_PREFIX + reused,
					KstDateRange.nextKstMidnight(this.clock.instant()));
		});
	}

	/** 메모리의 완료 작업을 저장한다. 실패해도 접수는 메모리 결과로 계속한다(다음 같은 키 재접수가 다시 저장한다). */
	private void saveQuietly(StoredAiJob job, UUID productId, KstDateRange period, String requestId) {
		try {
			this.resultHandler.save(job, productId, period);
		}
		catch (DataAccessException ex) {
			logger.error("failed to store the completed insight result; reusing it from memory: jobId={} requestId={} reason={}",
					job.jobId(), requestId, ex.getClass().getSimpleName());
		}
	}

	/**
	 * 같은 키로 진행 중이라고 보관된 작업을 돌려주기 전에 AI에 한 번 물어 갱신한다(작업 조회 때와 같은 {@link AiJobService#refresh}).
	 * 조회하는 사람이 없으면 AI가 끝낸 작업도 메모리에서는 진행 중으로 남기 때문이다.
	 * <ul>
	 * <li>갱신 뒤에도 진행 중이면 그 작업을 쓴다.</li>
	 * <li>끝났으면(COMPLETED·FAILED) 중복으로 보지 않는다(비어 있음, 새 작업). FAILED면 이 갱신이 운영자 알림을 한 번 보낸다.</li>
	 * <li>AI가 작업을 모르면(404) 보관소에서도 지워지므로 새 작업이다.</li>
	 * <li>AI 조회가 그 밖의 이유로 실패하면(503·504 등) 오류를 전달하지 않고 보관된 작업을 그대로 쓴다. 작업은 여전히 유효할 수 있고,
	 * 접수 요청의 실패 원인이 아니기 때문이다(새로 접수해도 같은 AI가 불안정하다). 다음 작업 조회가 다시 갱신한다.</li>
	 * </ul>
	 */
	private Optional<StoredAiJob> reuseIfStillActive(StoredAiJob job, String requestId) {
		try {
			StoredAiJob refreshed = this.jobs.refresh(job, requestId);
			return refreshed.isActive() ? Optional.of(refreshed) : Optional.empty();
		}
		catch (BusinessException ex) {
			if (ex.getErrorCode() == ErrorCode.JOB_NOT_FOUND) {
				return Optional.empty();
			}
			logger.warn("could not refresh the stored insight job; returning it as is: jobId={} requestId={} code={}",
					job.jobId(), requestId, ex.getErrorCode().name());
			return Optional.of(job);
		}
		catch (ForwardedErrorException ex) {
			logger.warn("could not refresh the stored insight job; returning it as is: jobId={} requestId={} code={}",
					job.jobId(), requestId, ex.getCode());
			return Optional.of(job);
		}
	}

	/**
	 * 대시보드와 같은 계산을 한 번 하고(주 단위, 자기 트랜잭션), 고른 기간(운영 기간과 겹치는 부분)에 고유 조회자가 한 명도 없으면 422
	 * {@code NO_DATA}, 있으면 그 결과로 AI 입력을 만든다. 계산이 끝나 트랜잭션이 닫힌 뒤에 돌아오므로 이 뒤의 잠금 대기·AI 호출은 DB 연결을 잡지 않는다.
	 * 지표 서비스가 소유 확인을 한 번 더 하지만 이미 통과한 요청이라 결과는 같다.
	 */
	private AiInsightInput buildInput(AuthenticatedAccount account, Product product, KstDateRange period) {
		ProductMetricsResponse metrics = this.dashboard.metrics(account, product.getId(), period.from().toString(),
				period.to().toString(), UNIT);
		if (metrics.core().uniqueViewers() <= 0) {
			throw new BusinessException(ErrorCode.NO_DATA);
		}
		return this.inputMapper.build(metrics);
	}

	private AiJobAccepted submitToAi(UUID productId, KstDateRange period, AiInsightInput input, String requestId) {
		AiJobAccepted accepted;
		try {
			accepted = this.client.submit(AI_PATH,
					new AiInsightRequest(productId, period.from().toString(), period.to().toString(), UNIT, input),
					requestId);
		}
		catch (ForwardedErrorException ex) {
			if (ex.getStatus().value() == 400 && AI_INVALID_INPUT.equals(ex.getCode())) {
				// 사용자가 고칠 수 있는 입력 오류가 아니라 backend가 AI에 보낸 요청이 틀린 것이다. AI 원문(내부 필드명 등)은 화면에 보내지 않는다.
				logger.error("AI rejected the insight request as INVALID_INPUT (backend request bug): requestId={} aiMessage={} aiDetails={}",
						requestId, ex.getMessage(), ex.getDetails());
				throw new BusinessException(ErrorCode.INTERNAL_ERROR);
			}
			throw ex;
		}
		if (!JOB_ID.matcher(accepted.jobId()).matches()) {
			// 경로에 쓸 수 없는 ID는 작업 조회 때 AI를 부를 수 없다. 계약이 어긋난 응답이라 보관하지 않는다.
			logger.warn("AI accepted the insight request with a jobId that cannot be used in a path: requestId={}",
					requestId);
			throw new BusinessException(ErrorCode.AI_UNAVAILABLE);
		}
		return accepted;
	}

	private static InsightAcceptedResponse response(StoredAiJob job) {
		return new InsightAcceptedResponse(job.jobId(), TYPE, job.status(), STATUS_URL_PREFIX + job.jobId(), null);
	}

	/**
	 * 같은 기업·상품·기간을 가리키는 키. 기업·상품 ID가 들어 있어 로그에 남기지 않는다.
	 */
	private static String dedupeKey(UUID companyId, UUID productId, KstDateRange period) {
		return companyId + "|" + productId + "|" + period.from() + "|" + period.to();
	}

	/**
	 * 이 키의 잠금을 잡는다. 같은 키의 접수만 서로 기다리고 다른 키의 접수는 기다리지 않는다. 키를 쓰는 접수가 없어지면
	 * {@link #release}가 맵에서 지운다.
	 */
	private KeyLock acquire(String key) {
		KeyLock keyLock = this.keyLocks.compute(key, (ignored, existing) -> {
			KeyLock result = (existing != null) ? existing : new KeyLock();
			result.users++;
			return result;
		});
		keyLock.lock.lock();
		return keyLock;
	}

	private void release(String key, KeyLock keyLock) {
		keyLock.lock.unlock();
		this.keyLocks.compute(key, (ignored, existing) -> {
			existing.users--;
			return (existing.users == 0) ? null : existing;
		});
	}

	/** 키 하나의 잠금과 그 키를 쓰는(기다리는 중 포함) 접수 수. 수는 {@code keyLocks.compute} 안에서만 바꾼다. */
	private static final class KeyLock {

		private final ReentrantLock lock = new ReentrantLock();

		private int users;

	}

	/**
	 * 본문 객체의 문자열 필드. 없거나 JSON null이면 {@code null}(생략). 문자열이 아닌 값은 형식이 틀린 값으로 보도록 JSON 글자 그대로
	 * 돌려준다({@code RequestedPeriod}가 400 {@code INVALID_RANGE}로 거절한다). 본문이 있는데 객체가 아니면 400
	 * {@code INVALID_INPUT}이다.
	 */
	private static String text(JsonNode body, String field) {
		if (body == null || body.isNull()) {
			return null;
		}
		if (!body.isObject()) {
			throw new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
					Map.of("fields", List.of(Map.of("field", "body", "reason", "요청 본문은 { from, to } JSON 객체여야 합니다."))));
		}
		JsonNode value = body.get(field);
		if (value == null || value.isNull()) {
			return null;
		}
		return value.isString() ? value.stringValue() : value.toString();
	}

	/**
	 * AI 서버 {@code POST /ai/v1/insights}의 본문(camelCase, ai#67 {@code docs/api/insight-input.md} 3절). 기업·소비자 ID와 상품명은
	 * 싣지 않는다.
	 * @param from 시작일 YYYY-MM-DD(KST, 포함). 정규화한 요청 기간이다
	 * @param to 종료일 YYYY-MM-DD(KST, 포함). 정규화한 요청 기간이다
	 * @param unit 늘 {@code week}
	 * @param input AI 입력(대시보드 지표 응답으로 만든 집계·서버 판정)
	 */
	private record AiInsightRequest(UUID productId, String from, String to, String unit, AiInsightInput input) {

	}

}
