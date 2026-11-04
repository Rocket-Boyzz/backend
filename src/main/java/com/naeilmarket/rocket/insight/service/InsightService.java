package com.naeilmarket.rocket.insight.service;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

import org.springframework.stereotype.Service;

import com.naeilmarket.rocket.ai.client.AiJobAccepted;
import com.naeilmarket.rocket.ai.client.AiServerClient;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.error.ForwardedErrorException;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery;
import com.naeilmarket.rocket.dashboard.service.KstDateRange;
import com.naeilmarket.rocket.dashboard.service.RequestedPeriod;
import com.naeilmarket.rocket.insight.dto.InsightAcceptedResponse;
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
 * 0명 422 {@code NO_DATA} → 중복 확인 → AI 접수. <b>권한 확인은 AI 서버를 부르기 전에 끝낸다.</b> 상품 상태로 막지 않는다(내린 상품도
 * 소유 기업은 접수할 수 있다).</li>
 * <li>기간은 대시보드와 같은 규칙({@link RequestedPeriod})으로 정규화한다(생략하면 운영 기간). AI에는 정규화한 {@code from}·{@code to}와
 * 상품 ID, {@code unit=week}만 보낸다(인사이트는 항상 주 단위, ADR-040). 기업·소비자 ID나 지표 값은 보내지 않는다. AI 입력용 집계(ROC-187)는
 * 이 서비스가 보내지 않는다.</li>
 * <li>NO_DATA는 대시보드와 같은 지표 쿼리({@link ProductMetricsQuery#countCore})의 고유 조회자 수로 판단한다(운영 기간과 겹치는 부분만 센다).
 * 소표본은 거절하지 않는다(ADR-039).</li>
 * <li>중복 방지 키는 (기업 ID, 상품 ID, 정규화한 from, to)다. 같은 키의 {@code CREATED}·{@code RUNNING} 작업이 있으면 AI를 부르지 않고 그
 * 작업의 jobId를 202로 준다. 끝난 작업이나 보관 기간이 지난 작업은 중복으로 보지 않는다. 같은 키의 접수는 키 해시로 고른 잠금 하나 안에서 확인·AI
 * 호출·보관을 하므로 동시에 와도 AI를 한 번만 부른다. 서로 다른 키가 같은 잠금을 쓰면 AI 접수 호출 동안 기다린다(AI 접수는 202로 바로 끝난다).</li>
 * <li>AI 접수가 실패하면 보관소에 아무것도 남기지 않는다. AI의 오류는 그대로 전달하되(상태·code·message·details), 400 {@code INVALID_INPUT}은
 * backend가 AI에 보낸 요청이 잘못된 것이므로 500 {@code INTERNAL_ERROR}로 바꾸고 AI 원문은 ERROR 로그에만 남긴다.</li>
 * <li>보관소가 진행 중 작업만으로 꽉 찼으면 AI를 부르기 전에 503 {@code AI_UNAVAILABLE}로 거절한다.</li>
 * <li>DB 연결을 AI 호출 동안 잡지 않는다(트랜잭션 없음. 상품 조회·지표 조회는 각각 짧게 끝난다).</li>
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

	private static final String CAPACITY_MESSAGE = "AI 요청이 많아 지금은 접수할 수 없습니다. 잠시 후 다시 시도해 주세요.";

	private static final String AI_INVALID_INPUT = "INVALID_INPUT";

	private static final int LOCK_STRIPES = 64;

	private static final Logger logger = LoggerFactory.getLogger(InsightService.class);

	private final ProductRepository products;

	private final ProductMetricsQuery metrics;

	private final Clock clock;

	private final AiJobStore store;

	private final AiServerClient client;

	private final ReentrantLock[] locks = new ReentrantLock[LOCK_STRIPES];

	public InsightService(ProductRepository products, ProductMetricsQuery metrics, Clock clock, AiJobStore store,
			AiServerClient client) {
		this.products = products;
		this.metrics = metrics;
		this.clock = clock;
		this.store = store;
		this.client = client;
		for (int i = 0; i < this.locks.length; i++) {
			this.locks[i] = new ReentrantLock();
		}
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
		requireViewers(product, operating, period);

		String key = dedupeKey(companyId, product.getId(), period);
		ReentrantLock lock = lockFor(key);
		lock.lock();
		try {
			Optional<StoredAiJob> active = this.store.findActive(key);
			if (active.isPresent()) {
				return response(active.get());
			}
			if (!this.store.hasRoom()) {
				logger.warn("AI job store is full of unfinished jobs; rejected the insight request: requestId={} size={}",
						requestId, this.store.size());
				throw new BusinessException(ErrorCode.AI_UNAVAILABLE, CAPACITY_MESSAGE, Map.of());
			}
			AiJobAccepted accepted = submitToAi(product.getId(), period, requestId);
			return response(this.store.add(accepted.jobId(), TYPE, companyId, key, accepted.status()));
		}
		finally {
			lock.unlock();
		}
	}

	/** 고른 기간(운영 기간과 겹치는 부분)에 고유 조회자가 한 명도 없으면 422 {@code NO_DATA}. */
	private void requireViewers(Product product, KstDateRange operating, KstDateRange period) {
		long viewers = operating.intersect(period)
			.map((counted) -> this.metrics.countCore(product.getId(), counted.startInclusive(), counted.endExclusive())
				.uniqueViewers())
			.orElse(0L);
		if (viewers <= 0) {
			throw new BusinessException(ErrorCode.NO_DATA);
		}
	}

	private AiJobAccepted submitToAi(UUID productId, KstDateRange period, String requestId) {
		AiJobAccepted accepted;
		try {
			accepted = this.client.submit(AI_PATH,
					new AiInsightRequest(productId, period.from().toString(), period.to().toString(), UNIT), requestId);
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
		return new InsightAcceptedResponse(job.jobId(), TYPE, job.status(), STATUS_URL_PREFIX + job.jobId());
	}

	/**
	 * 같은 기업·상품·기간을 가리키는 키. 기업·상품 ID가 들어 있어 로그에 남기지 않는다.
	 */
	private static String dedupeKey(UUID companyId, UUID productId, KstDateRange period) {
		return companyId + "|" + productId + "|" + period.from() + "|" + period.to();
	}

	private ReentrantLock lockFor(String key) {
		return this.locks[Math.floorMod(key.hashCode(), this.locks.length)];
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
	 * AI 서버 {@code POST /ai/v1/insights}의 본문(camelCase). 기업·소비자 ID와 지표 값은 싣지 않는다.
	 * @param from 시작일 YYYY-MM-DD(KST, 포함)
	 * @param to 종료일 YYYY-MM-DD(KST, 포함)
	 * @param unit 늘 {@code week}
	 */
	private record AiInsightRequest(UUID productId, String from, String to, String unit) {

	}

}
