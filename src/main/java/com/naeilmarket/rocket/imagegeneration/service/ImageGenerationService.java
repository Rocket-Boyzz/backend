package com.naeilmarket.rocket.imagegeneration.service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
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
import com.naeilmarket.rocket.dashboard.service.KstDateRange;
import com.naeilmarket.rocket.imagegeneration.config.ImageGenerationProperties;
import com.naeilmarket.rocket.imagegeneration.dto.ImageGenerationAcceptedResponse;
import com.naeilmarket.rocket.imagegeneration.dto.ImageGenerationRequest;
import com.naeilmarket.rocket.imagegeneration.persistence.ImageGeneration;
import com.naeilmarket.rocket.imagegeneration.persistence.ImageGenerationRepository;
import com.naeilmarket.rocket.imagegeneration.persistence.ImageGenerationStatus;
import com.naeilmarket.rocket.imagegeneration.service.ImageGenerationLimits.Rejection;
import com.naeilmarket.rocket.productdraft.service.ProductInputRules;

import static com.naeilmarket.rocket.productdraft.service.ProductInputRules.field;
import static com.naeilmarket.rocket.productdraft.service.ProductInputRules.isAbsent;
import static com.naeilmarket.rocket.productdraft.service.ProductInputRules.isBlank;

/**
 * 대표 이미지 생성 요청 접수(ROC-303, ai 저장소 ADR 2026-11-12 대표 이미지 생성 §1·§3, README 「대표 이미지 생성」).
 * 입력을 설명 초안과 같은 규칙({@link ProductInputRules})으로 검사하고, 그룹 3회·입력 그대로·하루 상한·진행 중({@link ImageGenerationLimits})을
 * 판정한 뒤, 세부 카테고리 이름과 중분류 코드로 AI 서버 {@code POST /ai/v1/image-drafts}에 접수하고 설명 초안과 같은 서버 메모리
 * 보관소({@link AiJobStore})에 작업을 둔다. 결과(이미지 저장)는 작업 조회가 {@link ImageDraftResultHandler}로 처리한다.
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>검사 순서(앞에서 걸린 하나만 응답): 기업 확인 → 입력 400 → 그룹 3회 409 → 입력 그대로 409 → 하루 상한 429 → 진행 중 409 → 보관소 자리 503
 * → AI 접수(오류는 그대로 전달).</li>
 * <li>횟수는 같은 기업·같은 그룹의 기록만 센다(다른 기업이 같은 그룹 uuid를 써도 섞이지 않는다). 하루 상한은 Asia/Seoul 날짜의 그 기업
 * 요청 전체를 센다(failed·10분 지난 requested 포함, 사용자 결정 2026-11-12).</li>
 * <li>10분이 지난 {@code requested} 기록은 실패로 보고 처리할 때 {@code failed}로 바꾼다(그 기업의 모든 그룹). 그래서 그룹 횟수·진행 중
 * 검사에서 빠진다(하루 상한은 센다).</li>
 * <li>판정부터 기록 추가까지를 기업 단위 잠금({@code COMPANY_LOCKS})으로 직렬화한다. 같은 그룹을 두 번 눌러도 접수는 한 번뿐이고 하루 상한도 넘지
 * 않는다. 서버 한 대 전제다(AI 작업 보관소가 서버 메모리라 같은 전제).</li>
 * <li>AI 접수가 실패하면 기록을 남기지 않는다(횟수를 쓰지 않는다). 접수한 뒤 기록 추가가 실패하면 보관한 작업을 지운다.</li>
 * <li>상품 입력(상품명·특징·키워드)은 로그에 남기지 않는다.</li>
 * </ul>
 */
@Service
@EnableConfigurationProperties(ImageGenerationProperties.class)
public class ImageGenerationService {

	/** 작업 종류. 접수·조회 응답의 {@code type}이다. */
	public static final String TYPE = "image_draft";

	/** AI 서버 경로({@code /ai/v1} 뒤). 사용자 입력을 넣지 않는 상수다. */
	static final String AI_PATH = "/image-drafts";

	/** 보관소 중복 방지 키 앞부분. 뒤에 jobId를 붙여 작업마다 다른 키가 되게 한다(중복 방지는 생성 기록이 맡는다). */
	static final String DEDUPE_KEY_PREFIX = "image_draft:";

	static final String GENERATION_GROUP_REQUIRED = "생성 그룹 ID를 입력해 주세요.";

	static final String GENERATION_GROUP_INVALID = "생성 그룹 ID는 uuid 형식으로 입력해 주세요.";

	static final String MID_CATEGORY_MISSING = "중분류를 찾을 수 없는 카테고리입니다.";

	private static final String STATUS_URL_PREFIX = "/api/v1/ai-jobs/";

	private static final Pattern JOB_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

	private static final Pattern UUID_TEXT = Pattern
		.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

	private static final int LOCK_STRIPES = 64;

	private static final Logger logger = LoggerFactory.getLogger(ImageGenerationService.class);

	/** 기업 단위로 판정과 기록 추가를 직렬화하는 잠금(기업 ID 해시로 고른다). */
	private final Object[] companyLocks = newLocks();

	private final CategoryRepository categories;

	private final ImageGenerationRepository generations;

	private final AiJobStore store;

	private final AiServerClient aiServerClient;

	private final AiJobFailureNotifier notifier;

	private final ImageGenerationProperties properties;

	private final Clock clock;

	public ImageGenerationService(CategoryRepository categories, ImageGenerationRepository generations,
			AiJobStore store, AiServerClient aiServerClient, AiJobFailureNotifier notifier,
			ImageGenerationProperties properties, Clock clock) {
		this.categories = categories;
		this.generations = generations;
		this.store = store;
		this.aiServerClient = aiServerClient;
		this.notifier = notifier;
		this.properties = properties;
		this.clock = clock;
	}

	/**
	 * @param requestId 이 요청의 requestId. AI 접수에 {@code X-Request-Id}로 넘긴다
	 * @throws BusinessException 401·403, 400(입력), 409 {@code IMAGE_GENERATION_LIMIT}·{@code IMAGE_INPUT_UNCHANGED}·
	 * {@code IMAGE_GENERATION_IN_PROGRESS}, 429 {@code IMAGE_GENERATION_DAILY_LIMIT}, 503 {@code AI_UNAVAILABLE}
	 */
	public ImageGenerationAcceptedResponse submit(AuthenticatedAccount account, ImageGenerationRequest request,
			String requestId) {
		UUID companyId = Ownership.requireCompany(account);
		ValidInput input = validate((request != null) ? request : ImageGenerationRequest.EMPTY);

		synchronized (lockFor(companyId)) {
			return submitLocked(companyId, input, requestId);
		}
	}

	private ImageGenerationAcceptedResponse submitLocked(UUID companyId, ValidInput input, String requestId) {
		Instant now = this.clock.instant();
		// 10분이 지난 requested는 실패로 본다(그룹 횟수·진행 중 판정에서 뺀다). 하루 상한은 이 상태와 무관하게 오늘 요청 전체를 센다.
		this.generations.expireStale(companyId, now.minus(ImageGenerationLimits.IN_PROGRESS_WINDOW));

		List<ImageGeneration> attempts = this.generations.findByGroup(companyId, input.groupId());
		KstDateRange today = new KstDateRange(KstDateRange.kstDate(now), KstDateRange.kstDate(now));
		int dailyCount = this.generations.countBetween(companyId, today.startInclusive(),
				today.endExclusive());
		int dailyLimit = this.properties.dailyLimitPerCompany();
		Optional<Rejection> rejection = ImageGenerationLimits.check(attempts, dailyCount, dailyLimit,
				input.inputHash(), now);
		if (rejection.isPresent()) {
			throw rejected(rejection.get(), dailyLimit);
		}
		int attemptNo = ImageGenerationLimits.countedAttempts(attempts, now) + 1;

		if (!this.store.hasRoom()) {
			logger.warn("AI job store is full of unfinished jobs; rejected the image generation request: requestId={} size={}",
					requestId, this.store.size());
			throw new BusinessException(ErrorCode.AI_UNAVAILABLE, AiJobStore.CAPACITY_MESSAGE, Map.of());
		}
		AiJobAccepted accepted = this.aiServerClient.submit(AI_PATH, input.aiRequest(), requestId);
		if (!JOB_ID.matcher(accepted.jobId()).matches()) {
			// 경로에 쓸 수 없는 ID는 작업 조회 때 AI를 부를 수 없다. 계약이 어긋난 응답이라 보관하지 않는다.
			logger.warn("AI accepted the image generation request with a jobId that cannot be used in a path: requestId={}",
					requestId);
			throw new BusinessException(ErrorCode.AI_UNAVAILABLE);
		}
		StoredAiJob stored = this.store
			.add(accepted.jobId(), TYPE, companyId, DEDUPE_KEY_PREFIX + accepted.jobId(), accepted.status())
			.orElseThrow(() -> {
				// 이미 보관 중인 작업의 ID와 같다. 덮어쓰면 다른 작업(다른 기업 것일 수 있음)이 바뀌므로 보관하지 않는다.
				logger.warn("AI accepted the image generation request with a jobId that is already stored; rejected it: requestId={}",
						requestId);
				return new BusinessException(ErrorCode.AI_UNAVAILABLE);
			});

		boolean failedAtAcceptance = stored.status() == AiJobStatus.FAILED;
		try {
			this.generations.insert(companyId, input.groupId(), input.inputHash(), stored.jobId(),
					failedAtAcceptance ? ImageGenerationStatus.FAILED : ImageGenerationStatus.REQUESTED, now);
		}
		catch (RuntimeException ex) {
			// 기록이 없으면 이 작업이 끝나도 어느 그룹의 몇 번째 시도인지 알 수 없다. 작업을 남기지 않고 원래 오류를 응답한다.
			this.store.remove(stored.jobId());
			throw ex;
		}
		AiJobLog.accepted(stored, requestId);
		if (failedAtAcceptance) {
			notifyFailedAtAcceptance(stored, requestId);
		}
		return new ImageGenerationAcceptedResponse(stored.jobId(), TYPE, stored.status(),
				STATUS_URL_PREFIX + stored.jobId(), attemptNo, remainingRetries(attemptNo));
	}

	/** 남은 다시 만들기 횟수(최대 횟수 − 몇 번째 시도). */
	static int remainingRetries(int attemptNo) {
		return Math.max(0, ImageGenerationLimits.MAX_ATTEMPTS - attemptNo);
	}

	private static BusinessException rejected(Rejection rejection, int dailyLimit) {
		return switch (rejection) {
			case LIMIT -> new BusinessException(ErrorCode.IMAGE_GENERATION_LIMIT,
					ErrorCode.IMAGE_GENERATION_LIMIT.message(),
					Map.of("maxAttempts", ImageGenerationLimits.MAX_ATTEMPTS));
			case UNCHANGED -> new BusinessException(ErrorCode.IMAGE_INPUT_UNCHANGED);
			case DAILY_LIMIT -> new BusinessException(ErrorCode.IMAGE_GENERATION_DAILY_LIMIT,
					ErrorCode.IMAGE_GENERATION_DAILY_LIMIT.message(), Map.of("limit", dailyLimit));
			case IN_PROGRESS -> new BusinessException(ErrorCode.IMAGE_GENERATION_IN_PROGRESS);
		};
	}

	/**
	 * 접수 응답부터 FAILED인 작업의 운영자 알림. 작업 조회는 끝난 작업에 AI를 다시 부르지 않아 알림을 보낼 기회가 없으므로 여기서 한 번 보낸다
	 * (설명 초안 접수와 같다). 알림이 실패해도 접수 응답은 준다.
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

	private ValidInput validate(ImageGenerationRequest input) {
		List<Map<String, String>> missing = new ArrayList<>();
		if (isAbsent(input.generationGroupId()) || isBlankText(input.generationGroupId())) {
			missing.add(field("generationGroupId", GENERATION_GROUP_REQUIRED));
		}
		if (isBlank(input.name())) {
			missing.add(field("name", ProductInputRules.NAME_REQUIRED));
		}
		if (isAbsent(input.categoryId())) {
			missing.add(field("categoryId", ProductInputRules.CATEGORY_REQUIRED));
		}
		if (isBlank(input.keyFeatures())) {
			missing.add(field("keyFeatures", ProductInputRules.KEY_FEATURES_REQUIRED));
		}
		if (!missing.isEmpty()) {
			throw ProductInputRules.requiredFieldMissing(missing);
		}

		// uuid가 아닌 값·정수가 아닌 카테고리 ID를 다른 값으로 바꿔 받지 않는다.
		List<Map<String, String>> invalid = new ArrayList<>();
		Optional<UUID> groupId = parseGroupId(input.generationGroupId());
		if (groupId.isEmpty()) {
			invalid.add(field("generationGroupId", GENERATION_GROUP_INVALID));
		}
		if (!input.categoryId().isInt()) {
			invalid.add(field("categoryId", ProductInputRules.CATEGORY_NOT_INTEGER));
		}
		if (!invalid.isEmpty()) {
			throw ProductInputRules.invalidInput(invalid);
		}
		int categoryId = input.categoryId().intValue();

		List<String> keywords = ProductInputRules.cleanKeywords(input.keywords());
		if (keywords.size() > ProductInputRules.MAX_KEYWORDS) {
			throw new BusinessException(ErrorCode.TOO_MANY_KEYWORDS);
		}

		Optional<Category> category = this.categories.findById(categoryId);
		Optional<String> categoryProblem = ProductInputRules.categoryProblem(category);
		if (categoryProblem.isPresent()) {
			throw ProductInputRules.invalidInput(List.of(field("categoryId", categoryProblem.get())));
		}
		String midCategoryCode = midCategoryCode(category.get())
			.orElseThrow(() -> ProductInputRules.invalidInput(List.of(field("categoryId", MID_CATEGORY_MISSING))));

		String name = input.name().strip();
		String keyFeatures = input.keyFeatures().strip();
		// 가격·용량·설명은 보내지 않는다. 이미지에 숫자를 넣지 않기 위해서다(AI ADR §2).
		AiImageDraftRequest aiRequest = new AiImageDraftRequest(name, category.get().getName(), midCategoryCode,
				keyFeatures, keywords);
		return new ValidInput(groupId.get(), ImageInputFingerprint.hash(name, keyFeatures, categoryId, keywords),
				aiRequest);
	}

	/** 세부 카테고리의 상위(depth 2) 중분류의 네이버 카테고리 코드. AI가 이 코드로 스타일을 정한다. */
	private Optional<String> midCategoryCode(Category leaf) {
		if (leaf.getParentCategoryId() == null) {
			return Optional.empty();
		}
		return this.categories.findById(leaf.getParentCategoryId())
			.filter((parent) -> parent.getDepth() == 2)
			.map(Category::getNaverCategoryCode);
	}

	private static boolean isBlankText(JsonNode value) {
		return value.isString() && value.stringValue().isBlank();
	}

	/** uuid 문자열(8-4-4-4-12)만 받는다. 중괄호·하이픈 없는 형식·짧은 형식은 받지 않는다. */
	private static Optional<UUID> parseGroupId(JsonNode value) {
		if (!value.isString() || !UUID_TEXT.matcher(value.stringValue().strip()).matches()) {
			return Optional.empty();
		}
		return Optional.of(UUID.fromString(value.stringValue().strip()));
	}

	private Object lockFor(UUID companyId) {
		return this.companyLocks[(companyId.hashCode() & Integer.MAX_VALUE) % LOCK_STRIPES];
	}

	private static Object[] newLocks() {
		Object[] locks = new Object[LOCK_STRIPES];
		for (int i = 0; i < locks.length; i++) {
			locks[i] = new Object();
		}
		return locks;
	}

	/** 검사를 통과한 입력. */
	private record ValidInput(UUID groupId, String inputHash, AiImageDraftRequest aiRequest) {

	}

	/**
	 * AI 서버에 보내는 대표 이미지 생성 요청 본문(AI ADR §2). 가격·용량·설명은 이미지에 숫자를 넣지 않으려고 보내지 않는다.
	 *
	 * @param name 상품명. 패키지 제목으로 그대로 쓴다
	 * @param categoryName 세부 카테고리(depth 3) 이름
	 * @param midCategoryCode 중분류(depth 2)의 네이버 카테고리 코드. 스타일을 정한다
	 * @param keyFeatures 기업이 쓴 특징
	 * @param keywords 정리한 키워드. 없으면 빈 목록
	 */
	@JsonPropertyOrder({ "name", "categoryName", "midCategoryCode", "keyFeatures", "keywords" })
	public record AiImageDraftRequest(String name, String categoryName, String midCategoryCode, String keyFeatures,
			List<String> keywords) {

		// 기업이 입력한 내용이 로그에 통째로 찍히지 않게 한다.
		@Override
		public String toString() {
			return "AiImageDraftRequest[categoryName=" + this.categoryName + ", midCategoryCode="
					+ this.midCategoryCode + ", keywords=" + this.keywords.size() + "]";
		}

	}

}
