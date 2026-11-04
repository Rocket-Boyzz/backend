package com.naeilmarket.rocket.introdraft.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Service;

import com.naeilmarket.rocket.ai.client.AiJobAccepted;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.client.AiServerClient;
import com.naeilmarket.rocket.ai.job.service.AiJobFailure;
import com.naeilmarket.rocket.ai.job.service.AiJobFailureNotifier;
import com.naeilmarket.rocket.ai.job.service.AiJobLog;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;
import com.naeilmarket.rocket.category.entity.Category;
import com.naeilmarket.rocket.category.persistence.CategoryRepository;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.introdraft.dto.IntroDraftAcceptedResponse;
import com.naeilmarket.rocket.introdraft.dto.IntroDraftRequest;
import com.naeilmarket.rocket.productdraft.service.ProductInputRules;

import static com.naeilmarket.rocket.productdraft.service.ProductInputRules.field;
import static com.naeilmarket.rocket.productdraft.service.ProductInputRules.isAbsent;
import static com.naeilmarket.rocket.productdraft.service.ProductInputRules.isBlank;

/**
 * 상품 설명 초안 생성 접수(API 명세서 §6 {@code POST /intro-drafts}, ROC-196, docs/adr/2026-11-04-intro-draft.md).
 * 입력을 수정본 저장과 같은 규칙({@link ProductInputRules})으로 검사하고, 카테고리 ID를 세부 카테고리 이름으로 바꿔 AI 서버
 * {@code POST /ai/v1/intro-drafts}에 접수한 뒤, 인사이트(ROC-186)와 같은 서버 메모리 보관소({@link AiJobStore})에 작업을 둔다. 결과는
 * 공통 작업 조회({@code GET /ai-jobs/{jobId}}, {@code AiJobService})가 AI가 준 그대로 돌려준다(docs/adr/2026-11-04-insight-jobs.md).
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>순서: 기업 확인 → 입력 검사(400) → 보관소 자리(진행 중 작업만으로 꽉 차면 AI를 부르지 않고 503) → AI 접수 → 보관. 인사이트 접수와 같다.</li>
 * <li>{@code jobId}는 AI가 준 값이다. 경로에 쓸 수 없는 모양이거나 이미 보관 중인 ID면 보관하지 않고 503 {@code AI_UNAVAILABLE}이다.</li>
 * <li>중복 요청을 막지 않는다(ADR-043 결정 4는 인사이트만). 그래서 중복 방지 키는 작업마다 다른 값({@value #DEDUPE_KEY_PREFIX} + jobId)을
 * 준다. {@link AiJobStore#findActive}에 걸리지 않고, 보관소 Javadoc이 {@code null}을 허용한다고 적지 않았기 때문이다.</li>
 * <li>접수 응답부터 {@code FAILED}면 작업 조회가 AI를 다시 부르지 않으므로(끝난 작업) 여기서 운영자 알림({@link AiJobFailureNotifier})을 한 번
 * 보낸다.</li>
 * <li>보관한 직후 {@code AI_JOB_ACCEPTED}를 jobId·requestId와 함께 남긴다({@link AiJobLog}, ROC-118). 상품 입력은 남기지 않는다.</li>
 * <li>초안·결과는 DB에 저장하지 않는다(ADR-007). 금지어가 든 초안을 다시 만들게 하지 않는다(ADR-014).</li>
 * </ul>
 */
@Service
public class IntroDraftService {

	/** 작업 종류. 접수·조회 응답의 {@code type}이다(명세서 §6). */
	public static final String TYPE = "intro_draft";

	/** AI 서버 경로({@code /ai/v1} 뒤). 사용자 입력을 넣지 않는 상수다. */
	static final String AI_PATH = "/intro-drafts";

	/** 보관소 중복 방지 키 앞부분. 뒤에 jobId를 붙여 작업마다 다른 키가 되게 한다(중복 방지 없음). */
	static final String DEDUPE_KEY_PREFIX = "intro_draft:";

	private static final String STATUS_URL_PREFIX = "/api/v1/ai-jobs/";

	/** 경로에 쓸 수 있는 jobId. {@code AiServerClient#getJob}이 받는 모양과 같다(인사이트 접수와 같은 검사). */
	private static final Pattern JOB_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

	private static final Logger logger = LoggerFactory.getLogger(IntroDraftService.class);

	private final CategoryRepository categories;

	private final AiJobStore store;

	private final AiServerClient aiServerClient;

	private final AiJobFailureNotifier notifier;

	private final Clock clock;

	public IntroDraftService(CategoryRepository categories, AiJobStore store, AiServerClient aiServerClient,
			AiJobFailureNotifier notifier, Clock clock) {
		this.categories = categories;
		this.store = store;
		this.aiServerClient = aiServerClient;
		this.notifier = notifier;
		this.clock = clock;
	}

	/**
	 * 검사 순서(앞에서 걸린 하나만 응답): 로그인 안 함 401·기업 아님 403 → 필수값 누락(name·categoryId·price·unitLabel·keyFeatures
	 * 중 빠진 항목 모두) → 가격·카테고리가 정수가 아니거나 전체 중량 형식이 틀림(400 {@code INVALID_INPUT}, 틀린 항목 모두) → 테스트 가격 →
	 * 키워드 개수 → 카테고리(400 {@code INVALID_INPUT}) → 보관소 자리(503 {@code AI_UNAVAILABLE}) → AI 접수(오류는 그대로 전달).
	 * @param requestId 이 요청의 requestId. AI 접수에 {@code X-Request-Id}로 넘긴다
	 */
	public IntroDraftAcceptedResponse submit(AuthenticatedAccount account, IntroDraftRequest request,
			String requestId) {
		UUID companyId = Ownership.requireCompany(account);
		AiIntroDraftRequest body = validate((request != null) ? request : IntroDraftRequest.EMPTY);

		if (!this.store.hasRoom()) {
			logger.warn("AI job store is full of unfinished jobs; rejected the intro draft request: requestId={} size={}",
					requestId, this.store.size());
			throw new BusinessException(ErrorCode.AI_UNAVAILABLE, AiJobStore.CAPACITY_MESSAGE, Map.of());
		}
		AiJobAccepted accepted = this.aiServerClient.submit(AI_PATH, body, requestId);
		if (!JOB_ID.matcher(accepted.jobId()).matches()) {
			// 경로에 쓸 수 없는 ID는 작업 조회 때 AI를 부를 수 없다. 계약이 어긋난 응답이라 보관하지 않는다.
			logger.warn("AI accepted the intro draft request with a jobId that cannot be used in a path: requestId={}",
					requestId);
			throw new BusinessException(ErrorCode.AI_UNAVAILABLE);
		}
		StoredAiJob stored = this.store
			.add(accepted.jobId(), TYPE, companyId, DEDUPE_KEY_PREFIX + accepted.jobId(), accepted.status())
			.orElseThrow(() -> {
				// 이미 보관 중인 작업의 ID와 같다. 덮어쓰면 다른 작업(다른 기업 것일 수 있음)이 바뀌므로 보관하지 않는다.
				logger.warn("AI accepted the intro draft request with a jobId that is already stored; rejected it: requestId={}",
						requestId);
				return new BusinessException(ErrorCode.AI_UNAVAILABLE);
			});
		AiJobLog.accepted(stored, requestId);
		if (stored.status() == AiJobStatus.FAILED) {
			notifyFailedAtAcceptance(stored, requestId);
		}
		return new IntroDraftAcceptedResponse(stored.jobId(), TYPE, stored.status(), STATUS_URL_PREFIX + stored.jobId());
	}

	/**
	 * 접수 응답부터 FAILED인 작업의 운영자 알림. 작업 조회는 끝난 작업에 AI를 다시 부르지 않아 알림을 보낼 기회가 없으므로 여기서 한 번 보낸다.
	 * 접수 응답에는 traceId·오류·시도 횟수가 없어 비워 보낸다. 알림이 실패해도 접수 응답은 준다({@code AiJobService}와 같다).
	 */
	private void notifyFailedAtAcceptance(StoredAiJob job, String requestId) {
		AiJobFailure failure = new AiJobFailure(job.jobId(), job.traceId(), job.type(), null, job.attempts(),
				this.clock.instant(), requestId);
		try {
			this.notifier.notifyFailed(failure);
		}
		catch (RuntimeException ex) {
			logger.error("failed to notify the failed AI job: jobId={} requestId={} reason={}", job.jobId(), requestId,
					ex.getClass().getSimpleName());
		}
	}

	private AiIntroDraftRequest validate(IntroDraftRequest input) {
		List<Map<String, String>> missing = new ArrayList<>();
		if (isBlank(input.name())) {
			missing.add(field("name", ProductInputRules.NAME_REQUIRED));
		}
		if (isAbsent(input.categoryId())) {
			missing.add(field("categoryId", ProductInputRules.CATEGORY_REQUIRED));
		}
		if (isAbsent(input.price())) {
			missing.add(field("price", ProductInputRules.PRICE_REQUIRED));
		}
		if (isBlank(input.unitLabel())) {
			missing.add(field("unitLabel", ProductInputRules.UNIT_LABEL_REQUIRED));
		}
		if (isBlank(input.keyFeatures())) {
			missing.add(field("keyFeatures", ProductInputRules.KEY_FEATURES_REQUIRED));
		}
		if (!missing.isEmpty()) {
			throw ProductInputRules.requiredFieldMissing(missing);
		}

		// 소수·문자열을 정수로 바꾸지 않는다. 전체 중량은 선택이라 있을 때만 형식을 본다.
		List<Map<String, String>> invalidNumbers = new ArrayList<>();
		if (!input.categoryId().isInt()) {
			invalidNumbers.add(field("categoryId", ProductInputRules.CATEGORY_NOT_INTEGER));
		}
		if (!input.price().isInt()) {
			invalidNumbers.add(field("price", ProductInputRules.PRICE_NOT_INTEGER));
		}
		Optional<BigDecimal> totalAmount = Optional.empty();
		if (!isAbsent(input.totalAmount())) {
			totalAmount = ProductInputRules.parseTotalAmount(input.totalAmount());
			if (totalAmount.isEmpty()) {
				invalidNumbers.add(field("totalAmount", ProductInputRules.TOTAL_AMOUNT_INVALID));
			}
		}
		if (!invalidNumbers.isEmpty()) {
			throw ProductInputRules.invalidInput(invalidNumbers);
		}
		int categoryId = input.categoryId().intValue();
		int price = input.price().intValue();

		if (price < ProductInputRules.MIN_TEST_PRICE) {
			throw new BusinessException(ErrorCode.INVALID_TEST_PRICE);
		}

		List<String> keywords = ProductInputRules.cleanKeywords(input.keywords());
		if (keywords.size() > ProductInputRules.MAX_KEYWORDS) {
			throw new BusinessException(ErrorCode.TOO_MANY_KEYWORDS);
		}

		Optional<Category> category = this.categories.findById(categoryId);
		Optional<String> categoryProblem = ProductInputRules.categoryProblem(category);
		if (categoryProblem.isPresent()) {
			throw ProductInputRules.invalidInput(List.of(field("categoryId", categoryProblem.get())));
		}

		String description = isBlank(input.description()) ? null : input.description().strip();
		// 중량 단위는 받지 않고 세부 카테고리의 단위를 쓴다(수정본 저장과 같다, ROC-180). 중량이 없으면 단위도 보내지 않는다.
		return new AiIntroDraftRequest(input.name().strip(), category.get().getName(), price,
				input.unitLabel().strip(), input.keyFeatures().strip(), description, keywords,
				totalAmount.map(IntroDraftService::plainNumber).orElse(null),
				totalAmount.isPresent() ? category.get().getAmountUnit() : null);
	}

	/** 뒤쪽 0을 뺀 값(600.50 → 600.5, 600.00 → 600). 지수 표기(6E+2)가 되지 않게 소수 자릿수를 0 밑으로 내리지 않는다. */
	private static BigDecimal plainNumber(BigDecimal amount) {
		BigDecimal stripped = amount.stripTrailingZeros();
		return (stripped.scale() < 0) ? stripped.setScale(0) : stripped;
	}

	/**
	 * AI 서버에 보내는 설명 초안 요청 본문. 명세서 AI §5의 {@code companyDescription} 대신 공통 ADR-033의 {@code keyFeatures}를 보낸다.
	 * ai 쪽(ROC-89)과 아직 맞추지 않은 제안 계약이다(ADR 「확인 필요」).
	 *
	 * @param categoryName 세부 카테고리 이름. 카테고리 ID는 보내지 않는다
	 * @param description 기업이 이미 쓴 설명. 없으면 {@code null}
	 * @param keywords 정리한 키워드. 없으면 빈 목록
	 * @param totalAmount 전체 중량. 없으면 {@code null}
	 * @param amountUnit {@code totalAmount}가 있을 때만 카테고리 단위({@code g}·{@code ml}), 아니면 {@code null}
	 */
	@JsonPropertyOrder({ "name", "categoryName", "price", "unitLabel", "keyFeatures", "description", "keywords",
			"totalAmount", "amountUnit" })
	public record AiIntroDraftRequest(String name, String categoryName, int price, String unitLabel,
			String keyFeatures, String description, List<String> keywords, BigDecimal totalAmount,
			String amountUnit) {

		// 기업이 입력한 내용이 로그에 통째로 찍히지 않게 한다.
		@Override
		public String toString() {
			return "AiIntroDraftRequest[categoryName=" + this.categoryName + ", price=" + this.price + ", keywords="
					+ this.keywords.size() + "]";
		}

	}

}
