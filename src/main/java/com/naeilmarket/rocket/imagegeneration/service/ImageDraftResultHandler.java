package com.naeilmarket.rocket.imagegeneration.service;

import java.time.Clock;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.naeilmarket.rocket.ai.client.AiJob;
import com.naeilmarket.rocket.ai.client.AiJobError;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.job.service.AiJobProgressHandler;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.imagegeneration.persistence.ImageGeneration;
import com.naeilmarket.rocket.imagegeneration.persistence.ImageGenerationRepository;
import com.naeilmarket.rocket.imagegeneration.persistence.ImageGenerationStatus;
import com.naeilmarket.rocket.productimage.config.ProductImageProperties;
import com.naeilmarket.rocket.productimage.entity.ProductImage;
import com.naeilmarket.rocket.productimage.persistence.ProductImageRepository;
import com.naeilmarket.rocket.productimage.service.ImageFormat;
import com.naeilmarket.rocket.productimage.storage.ImageStorage;
import com.naeilmarket.rocket.productimage.storage.ImageStorageException;

/**
 * 대표 이미지 생성({@code image_draft}) 작업의 조회 때 후처리(ROC-303, ai ADR 2026-11-12 대표 이미지 생성 §1·§3·§4). 스케줄러 없이 작업 조회가
 * 부를 때만 움직인다({@link AiJobProgressHandler}).
 *
 * <ul>
 * <li><b>AI가 COMPLETED를 처음 줄 때</b>({@link #beforeStore}, 보관소에 넣기 전): ① base64를 풀어 {@link ImageFormat}으로 WebP인지 내용으로 다시
 * 검사 → ② 저장소에 {@code product-images/{imageId}.webp}로 업로드(트랜잭션 밖) → ③ {@code productImage}(generated, companyId = 요청 기업)
 * 저장과 생성 기록 {@code completed}를 한 트랜잭션으로 → ④ 결과를 {@code { image: { id, url, mimeType }, style, check, attemptNo,
 * remainingRetries }}로 바꿔 보관소에 넣는다. <b>base64는 응답에도 보관소에도 남지 않는다</b>(보관소에 넣는 값이 변환된 결과다). {@code style}·{@code check}는
 * AI 계약 안의 값만 남기고({@link #convertCheck}) 결과에만 싣는다. {@code check}는 DB에 저장하지 않는다.</li>
 * <li><b>저장 실패</b>(base64·형식 오류, 업로드·DB 실패, 생성 기록 없음)는 작업을 {@code FAILED}({@code UPLOAD_FAILED})로 보인다. 기록은
 * {@code failed}로 둬 횟수에 넣지 않는다. 업로드 뒤 DB가 실패하면 올린 파일을 지운다(보상 삭제, 업로드 ADR과 같다).</li>
 * <li><b>AI가 FAILED</b>({@code IMAGE_GENERATION_FAILED}·{@code RESULT_EXPIRED})거나 작업을 모르면(404) 기록을 {@code failed}로 바꾼다.</li>
 * <li><b>10분이 지나 {@code failed}가 된 기록</b>도 그 뒤 완료가 확인되면 정상 저장하고 {@code completed}로 바꾼다.</li>
 * <li><b>같은 작업을 동시에 조회해도 한 번만 저장한다</b>: 작업 ID로 고른 잠금 안에서 처리하고, 처리 결과를 보관소에 반영될 때까지({@link #afterStore})
 * 기억해 뒤따르는 조회가 같은 결과를 받게 한다. 잠금 안에서 보관소의 작업이 이미 끝났으면 아무것도 하지 않는다(그 호출의 값은 보관소가
 * 버린다). 서버가 한 대라는 전제다.</li>
 * <li>로그에 이미지 내용(base64)·상품 입력을 남기지 않는다. 이미지 ID와 AI 작업 ID만 남긴다.</li>
 * </ul>
 */
@Component
class ImageDraftResultHandler implements AiJobProgressHandler {

	private static final Logger logger = LoggerFactory.getLogger(ImageDraftResultHandler.class);

	private static final String KEY_PREFIX = "product-images/";

	/** 검사하지 않은 것으로 보는 {@code check.result}. AI가 검사 호출에 실패했거나 계약 밖의 값을 줬을 때 쓴다. */
	private static final String UNCHECKED = "unchecked";

	/** AI 계약의 스타일(중분류 코드 → 구도). */
	private static final Set<String> STYLES = Set.of("package", "combo");

	/** AI 계약의 {@code check.result}. */
	private static final Set<String> CHECK_RESULTS = Set.of("pass", "warn", UNCHECKED);

	/** AI 계약의 {@code check.reasons}: 브랜드 흔적·제목 밖 글자·제목 불일치·소품. */
	private static final Set<String> CHECK_REASONS = Set.of("brand_trace", "extra_text", "title_mismatch", "props");

	/** 이미지 값을 뺀 작업 응답 JSON(상태·추적 ID·style·check 등)에 주는 여유. */
	static final int RESPONSE_OVERHEAD_BYTES = 64 * 1024;

	private static final int LOCK_STRIPES = 64;

	/** 보관소에 반영되기 전 처리 결과를 기억하는 수의 상한. 넘으면 가장 오래된 것부터 잊는다(이 경우에도 DB 기록으로 같은 결과를 만든다). */
	private static final int MAX_REMEMBERED = 256;

	private final ImageGenerationRepository generations;

	private final ProductImageRepository images;

	private final ImageStorage storage;

	private final AiJobStore store;

	private final TransactionTemplate transaction;

	private final JsonMapper jsonMapper;

	private final Clock clock;

	private final long maxImageBytes;

	/** 작업 ID로 고르는 잠금. */
	private final Object[] jobLocks = new Object[LOCK_STRIPES];

	/** 처리했지만 아직 보관소에 반영되지 않은 작업의 결과(작업 ID → 보관소에 넣을 작업). */
	private final Map<String, AiJob> outcomes = new LinkedHashMap<>();

	ImageDraftResultHandler(ImageGenerationRepository generations, ProductImageRepository images,
			ImageStorage storage, AiJobStore store, PlatformTransactionManager transactionManager,
			JsonMapper jsonMapper, Clock clock, ProductImageProperties imageProperties) {
		this.generations = generations;
		this.images = images;
		this.storage = storage;
		this.store = store;
		this.transaction = new TransactionTemplate(transactionManager);
		this.jsonMapper = jsonMapper;
		this.clock = clock;
		this.maxImageBytes = imageProperties.maxBytes().toBytes();
		for (int i = 0; i < this.jobLocks.length; i++) {
			this.jobLocks[i] = new Object();
		}
	}

	@Override
	public String type() {
		return ImageGenerationService.TYPE;
	}

	/**
	 * 작업 조회 응답에서 읽을 수 있는 최대 크기. 업로드 최대 크기({@code rocket.product-image.max-bytes})를 base64로 바꾼 길이에 JSON 여유
	 * ({@value #RESPONSE_OVERHEAD_BYTES}바이트)를 더한 값이다. 이보다 크면 503 {@code AI_UNAVAILABLE}이고, 그 안이지만 최대 크기를 넘는
	 * 이미지는 읽은 뒤 저장하지 않고 {@code UPLOAD_FAILED}로 실패시킨다.
	 */
	@Override
	public int maxResponseBytes() {
		// max-bytes는 int 끝까지 허용돼 base64 길이가 int를 넘을 수 있다. 넘치면 예외가 나 매 조회가 500이 되므로 int 안으로 줄인다.
		return (int) Math.min(base64Length(this.maxImageBytes) + RESPONSE_OVERHEAD_BYTES, Integer.MAX_VALUE);
	}

	/** 바이트 수를 base64(패딩 포함, 3바이트 → 4글자)로 바꾼 길이. */
	private static long base64Length(long bytes) {
		return (bytes + 2) / 3 * 4;
	}

	@Override
	public AiJob beforeStore(StoredAiJob stored, AiJob ai) {
		if (ai.status() == AiJobStatus.FAILED) {
			// 실패한 시도는 횟수에 넣지 않는다. DB 오류면 예외가 조회까지 올라가고 작업은 진행 중이라 다음 조회가 다시 한다.
			this.generations.markFailedByAiJobId(stored.jobId());
			return ai;
		}
		if (ai.status() != AiJobStatus.COMPLETED) {
			return ai;
		}
		synchronized (lockFor(stored.jobId())) {
			AiJob remembered = remembered(stored.jobId());
			if (remembered != null) {
				return remembered;
			}
			if (!isStillActive(stored.jobId())) {
				// 앞선 조회가 이미 끝낸 작업이다. 보관소는 끝난 작업을 다시 바꾸지 않으므로 이 값은 버려진다.
				return ai;
			}
			AiJob outcome = complete(stored, ai);
			remember(stored.jobId(), outcome);
			return outcome;
		}
	}

	@Override
	public void afterStore(StoredAiJob updated, AiJob ai, String requestId) {
		if (!updated.isActive()) {
			forget(updated.jobId());
		}
	}

	@Override
	public void onRemoved(String jobId) {
		// AI가 작업을 모른다(404). 완료를 확인할 수 없으니 실패한 시도로 돌려 횟수를 돌려준다.
		forget(jobId);
		this.generations.markFailedByAiJobId(jobId);
	}

	private AiJob complete(StoredAiJob stored, AiJob ai) {
		Optional<ImageGeneration> found = this.generations.findByAiJobId(stored.jobId());
		if (found.isEmpty()) {
			logger.error("AI completed the image job but its generation record is missing; not stored: jobId={}",
					stored.jobId());
			return failed(ai);
		}
		ImageGeneration generation = found.get();
		if (!generation.companyId().equals(stored.companyId())) {
			// 작업과 기록의 기업이 다르면 어느 쪽도 믿을 수 없다. 이 기업의 이미지로 저장하지 않는다.
			logger.error("image generation record and AI job belong to different companies; not stored: jobId={}",
					stored.jobId());
			return failed(ai);
		}
		JsonNode result = ai.result();
		if (generation.status() == ImageGenerationStatus.COMPLETED && generation.productImageId() != null) {
			// 이미 저장했는데 보관소에 반영되지 못했다. 다시 올리지 않고 저장한 이미지로 같은 결과를 만든다.
			return reuseStored(ai, generation, result);
		}

		Optional<byte[]> content = decode(result);
		if (content.isEmpty()) {
			logger.warn("AI completed the image job without a usable WebP image; not stored: jobId={}", stored.jobId());
			this.generations.markFailed(generation.id());
			return failed(ai);
		}
		byte[] bytes = content.get();
		UUID imageId = UUID.randomUUID();
		// 공개 URL에 기업 ID가 드러나지 않도록 key에는 이미지 ID만 넣는다(업로드와 같다).
		String storageKey = KEY_PREFIX + imageId + "." + ImageFormat.WEBP.extension();
		try {
			this.storage.put(storageKey, new ByteArrayResource(bytes), bytes.length, ImageFormat.WEBP.mimeType());
		}
		catch (ImageStorageException ex) {
			logger.error("Generated product image upload to storage failed: jobId={} key={}", stored.jobId(),
					storageKey, ex);
			deleteQuietly(storageKey, ex);
			this.generations.markFailed(generation.id());
			return failed(ai);
		}
		try {
			this.transaction.executeWithoutResult((status) -> {
				this.images.saveAndFlush(ProductImage.generated(imageId, generation.companyId(), storageKey,
						ImageFormat.WEBP.mimeType(), bytes.length));
				if (this.generations.markCompleted(generation.id(), imageId, this.clock.instant()) == 0) {
					throw new IllegalStateException("generation record is already completed");
				}
			});
		}
		catch (RuntimeException ex) {
			logger.error("Failed to save the generated product image; deleting the uploaded file: jobId={} key={}",
					stored.jobId(), storageKey, ex);
			deleteQuietly(storageKey, ex);
			this.generations.markFailed(generation.id());
			return failed(ai);
		}
		logger.info("IMAGE_DRAFT_STORED jobId={} imageId={}", stored.jobId(), imageId);
		int attemptNo = this.generations.countCountedBefore(generation) + 1;
		return completed(ai, convert(result, imageId, this.storage.publicUrl(storageKey), ImageFormat.WEBP.mimeType(),
				attemptNo));
	}

	private AiJob reuseStored(AiJob ai, ImageGeneration generation, JsonNode result) {
		Optional<ProductImage> image = this.images.findById(generation.productImageId());
		if (image.isEmpty()) {
			logger.error("generation record points to a missing image; not converted: imageId={}",
					generation.productImageId());
			return failed(ai);
		}
		int attemptNo = this.generations.countCountedBefore(generation) + 1;
		return completed(ai, convert(result, image.get().getId(), this.storage.publicUrl(image.get().getStorageKey()),
				image.get().getMimeType(), attemptNo));
	}

	/** AI 결과를 FE에 주는 모양으로 바꾼다. base64·promptVersion·크기는 싣지 않는다. */
	private JsonNode convert(JsonNode aiResult, UUID imageId, String url, String mimeType, int attemptNo) {
		ObjectNode converted = this.jsonMapper.createObjectNode();
		ObjectNode image = converted.putObject("image");
		image.put("id", imageId.toString());
		image.put("url", url);
		image.put("mimeType", mimeType);
		JsonNode style = (aiResult != null) ? aiResult.get("style") : null;
		// 계약(AI ADR §2) 밖의 스타일은 FE가 모르는 값이라 null로 둔다. 이미지는 그대로 쓸 수 있다.
		if (style != null && style.isString() && STYLES.contains(style.stringValue())) {
			converted.put("style", style.stringValue());
		}
		else {
			converted.putNull("style");
		}
		converted.set("check", convertCheck((aiResult != null) ? aiResult.get("check") : null));
		converted.put("attemptNo", attemptNo);
		converted.put("remainingRetries", ImageGenerationService.remainingRetries(attemptNo));
		return converted;
	}

	/**
	 * AI가 준 {@code check}를 계약 안의 값으로만 거른다(AI ADR §2). {@code result}가 {@code pass}·{@code warn}·{@code unchecked}가
	 * 아니거나 {@code check}가 객체가 아니면 검사하지 않은 것({@code unchecked}, 사유 없음)으로 본다. 검사는 경고일 뿐 결과를 막지 않는다.
	 * {@code reasons}는 {@code brand_trace}·{@code extra_text}·{@code title_mismatch}·{@code props}만 남기고(중복은 한 번) 계약 밖 항목·문자열이
	 * 아닌 항목만 버린다. 배열이 아니면 빈 목록이다. 나머지 필드(AI가 덧붙인 것)는 싣지 않는다.
	 */
	private JsonNode convertCheck(JsonNode check) {
		ObjectNode converted = this.jsonMapper.createObjectNode();
		JsonNode result = (check != null && check.isObject()) ? check.get("result") : null;
		if (result == null || !result.isString() || !CHECK_RESULTS.contains(result.stringValue())) {
			converted.put("result", UNCHECKED);
			converted.putArray("reasons");
			return converted;
		}
		converted.put("result", result.stringValue());
		ArrayNode reasons = converted.putArray("reasons");
		JsonNode given = check.get("reasons");
		if (given != null && given.isArray()) {
			Set<String> kept = new LinkedHashSet<>();
			for (JsonNode reason : given) {
				if (reason.isString() && CHECK_REASONS.contains(reason.stringValue())) {
					kept.add(reason.stringValue());
				}
			}
			kept.forEach(reasons::add);
		}
		return converted;
	}

	/** {@code result.image.base64}를 풀어 WebP인지 내용으로 검사한 바이트. 쓸 수 없으면 비어 있다. */
	private Optional<byte[]> decode(JsonNode result) {
		if (result == null) {
			return Optional.empty();
		}
		JsonNode base64 = result.path("image").path("base64");
		if (!base64.isString() || base64.stringValue().isEmpty()) {
			return Optional.empty();
		}
		String text = base64.stringValue();
		// 최대 크기를 넘는 값은 풀지 않는다(메모리). base64는 3바이트를 4글자로 쓴다.
		if (text.length() > base64Length(this.maxImageBytes)) {
			return Optional.empty();
		}
		byte[] bytes;
		try {
			bytes = Base64.getDecoder().decode(text);
		}
		catch (IllegalArgumentException ex) {
			return Optional.empty();
		}
		if (bytes.length == 0 || bytes.length > this.maxImageBytes) {
			return Optional.empty();
		}
		// 계약은 WebP다. 형식을 AI가 적은 mimeType이 아니라 내용으로 다시 검사한다(업로드와 같은 규칙).
		return ImageFormat.detect(bytes).filter((format) -> format == ImageFormat.WEBP).map((format) -> bytes);
	}

	/** 저장하지 못한 작업. 오류는 AI가 아니라 이 서버의 저장 실패다(UPLOAD_FAILED). */
	private static AiJob failed(AiJob ai) {
		AiJobError error = new AiJobError(ErrorCode.UPLOAD_FAILED.name(), ErrorCode.UPLOAD_FAILED.message(), Map.of());
		return new AiJob(ai.jobId(), ai.type(), AiJobStatus.FAILED, ai.traceId(), ai.attempts(), null, error);
	}

	private static AiJob completed(AiJob ai, JsonNode result) {
		return new AiJob(ai.jobId(), ai.type(), AiJobStatus.COMPLETED, ai.traceId(), ai.attempts(), result, null);
	}

	// 업로드·DB 저장이 실패하면 저장소에 파일이 고아로 남지 않게 지운다. 업로드는 시간 초과 뒤 실제로 저장됐을 수 있다. 지우지 못해도 원래 흐름을 이어 간다.
	private void deleteQuietly(String storageKey, RuntimeException original) {
		try {
			this.storage.delete(storageKey);
		}
		catch (RuntimeException deleteFailure) {
			original.addSuppressed(deleteFailure);
			logger.error("Failed to delete orphan generated product image after failure: key={}", storageKey,
					deleteFailure);
		}
	}

	private boolean isStillActive(String jobId) {
		return this.store.find(jobId).map(StoredAiJob::isActive).orElse(false);
	}

	private Object lockFor(String jobId) {
		return this.jobLocks[(jobId.hashCode() & Integer.MAX_VALUE) % LOCK_STRIPES];
	}

	private AiJob remembered(String jobId) {
		synchronized (this.outcomes) {
			return this.outcomes.get(jobId);
		}
	}

	private void remember(String jobId, AiJob outcome) {
		synchronized (this.outcomes) {
			this.outcomes.put(jobId, outcome);
			while (this.outcomes.size() > MAX_REMEMBERED) {
				String eldest = this.outcomes.keySet().iterator().next();
				this.outcomes.remove(eldest);
			}
		}
	}

	private void forget(String jobId) {
		synchronized (this.outcomes) {
			this.outcomes.remove(jobId);
		}
	}

}
