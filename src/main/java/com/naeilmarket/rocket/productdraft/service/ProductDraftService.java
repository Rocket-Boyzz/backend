package com.naeilmarket.rocket.productdraft.service;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.annotation.JsonDeserialize;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.category.entity.Category;
import com.naeilmarket.rocket.category.persistence.CategoryRepository;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.persistence.UniqueConstraints;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.common.web.ExactDecimalNodeDeserializer;
import com.naeilmarket.rocket.productdraft.dto.ProductDraftListItem;
import com.naeilmarket.rocket.productdraft.entity.ProductCheck;
import com.naeilmarket.rocket.productdraft.entity.ProductDraft;
import com.naeilmarket.rocket.productdraft.entity.ProductReview;
import com.naeilmarket.rocket.productdraft.entity.ProductRevision;
import com.naeilmarket.rocket.productdraft.entity.ProductRevision.RevisionContent;
import com.naeilmarket.rocket.productdraft.persistence.ProductCheckRepository;
import com.naeilmarket.rocket.productdraft.persistence.ProductDraftCursor;
import com.naeilmarket.rocket.productdraft.persistence.ProductDraftListQuery;
import com.naeilmarket.rocket.productdraft.persistence.ProductDraftRepository;
import com.naeilmarket.rocket.productdraft.persistence.ProductReviewRepository;
import com.naeilmarket.rocket.productdraft.persistence.ProductRevisionRepository;
import com.naeilmarket.rocket.productimage.entity.ProductImage;
import com.naeilmarket.rocket.productimage.persistence.ProductImageRepository;

/**
 * 상품 등록 건 생성·수정본 저장·목록·상세(API 명세서 §6, ADR-006, ADR 2026-10-29-product-draft-api).
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>단건(상세·수정본 저장)은 등록 건을 읽은 직후, 입력 검증·쓰기·응답 만들기보다 먼저 {@link Ownership#requireOwnedBy}로
 * 확인한다. 없으면 404 {@code DRAFT_NOT_FOUND}, 다른 기업 것이면 403 {@code FORBIDDEN_COMPANY}.</li>
 * <li>목록은 토큰의 기업 ID({@link Ownership#requireCompany})를 조회 조건으로만 쓴다.</li>
 * <li>수정본은 저장할 때마다 새 행이다. 기존 행은 고치지 않는다.</li>
 * <li>수정본을 저장할 때마다 같은 트랜잭션에서 문구 검사를 하고 결과 행을 남긴다(AIR-004). 금지어가 있어도 저장은 성공한다. 차단은 진열
 * 요청에서 한다(ADR 2026-10-29-content-check).</li>
 * <li>승인돼 진열된 등록 건(상품을 내린 것 포함)에는 수정본을 저장하지 않는다. 409 {@code PRODUCT_LISTED}(BR-018, ADR
 * 2026-10-29-listed-product-edit-lock). 심사 대기(pending) 중 저장은 막지 않는다({@code REVIEW_PENDING}은 확인 필요).</li>
 * </ul>
 */
@Service
public class ProductDraftService {

	static final int DEFAULT_PAGE_SIZE = 20;

	static final int MAX_PAGE_SIZE = 100;

	/** 수정본의 대표 이미지 외래 키(V1). 이미지가 사라진 것과 같은 "없는 이미지"로 응답할 때 제약 이름으로 알아본다. */
	private static final String IMAGE_FOREIGN_KEY = "productRevision_mainProductImageId_fkey";

	private static final String IMAGE_NOT_FOUND = "없는 이미지입니다.";

	private final ProductDraftRepository drafts;

	private final ProductRevisionRepository revisions;

	private final ProductCheckRepository checks;

	private final ProductReviewRepository reviews;

	private final ProductDraftListQuery listQuery;

	private final CategoryRepository categories;

	private final ProductImageRepository images;

	private final ProductCheckService checkService;

	private final JdbcTemplate jdbc;

	public ProductDraftService(ProductDraftRepository drafts, ProductRevisionRepository revisions,
			ProductCheckRepository checks, ProductReviewRepository reviews, ProductDraftListQuery listQuery,
			CategoryRepository categories, ProductImageRepository images, ProductCheckService checkService,
			JdbcTemplate jdbc) {
		this.drafts = drafts;
		this.revisions = revisions;
		this.checks = checks;
		this.reviews = reviews;
		this.listQuery = listQuery;
		this.categories = categories;
		this.images = images;
		this.checkService = checkService;
		this.jdbc = jdbc;
	}

	/**
	 * 토큰의 기업 소유로 등록 건을 만든다. 상태는 {@code draft}, 수정본은 아직 없다.
	 * @throws BusinessException entryPath가 analysis·direct가 아니면 400 {@code INVALID_ENTRY_PATH}
	 */
	@Transactional
	public ProductDraft create(AuthenticatedAccount account, String entryPath) {
		UUID companyId = Ownership.requireCompany(account);
		if (entryPath == null || !ProductDraft.ENTRY_PATHS.contains(entryPath)) {
			throw new BusinessException(ErrorCode.INVALID_ENTRY_PATH);
		}
		return this.drafts.saveAndFlush(new ProductDraft(companyId, entryPath, databaseNow()));
	}

	/**
	 * 등록 건에 새 수정본을 저장하고 등록 건의 최신 수정본·updatedAt을 바꾼 뒤, 새 수정본의 문구 검사 결과를 같은 트랜잭션에서 남긴다.
	 *
	 * <p>
	 * 검증 순서(앞에서 걸린 하나만 응답): 등록 건 없음(404) → 다른 기업(403) → 진열된 등록 건(409 {@code PRODUCT_LISTED}) →
	 * 필수값 누락(name·categoryId·price·totalAmount·unitLabel·keyFeatures·description·mainProductImageId 중 빠진 항목 모두) →
	 * 가격·카테고리가 정수가 아니거나 전체 중량 형식이 틀림(400 {@code INVALID_INPUT}, 틀린 항목 모두) → 테스트 가격 → 키워드 개수 →
	 * 카테고리·대표 이미지(400 {@code INVALID_INPUT}, 둘 다 틀리면 둘 다 fields에).
	 */
	@Transactional
	public SavedRevision saveRevision(AuthenticatedAccount account, UUID productDraftId, RevisionInput input) {
		// 행 잠금으로 읽어 같은 등록 건의 동시 저장을 줄 세운다. revisionNo가 겹치지 않는다.
		ProductDraft draft = this.drafts.findByIdForUpdate(productDraftId)
			.orElseThrow(() -> new BusinessException(ErrorCode.DRAFT_NOT_FOUND));
		UUID companyId = Ownership.requireOwnedBy(account, draft.getCompanyId());
		// 진열 중 수정은 하지 않는다(BR-018). 입력 검증보다 먼저라 본문이 틀려도 409다. 등록 건 행 잠금 아래에서 보므로, 승인과
		// 동시에 들어온 저장은 승인보다 먼저 커밋되거나(승인은 심사 대상 수정본으로 진열) 승인 뒤 approved를 읽고 409가 된다.
		if (draft.isListed()) {
			throw new BusinessException(ErrorCode.PRODUCT_LISTED);
		}

		RevisionContent content = validate(companyId, (input != null) ? input : RevisionInput.EMPTY);

		int revisionNo = this.revisions.findMaxRevisionNo(draft.getId()) + 1;
		ProductRevision revision;
		try {
			revision = this.revisions.saveAndFlush(new ProductRevision(draft.getId(), revisionNo, content, databaseNow()));
		}
		catch (DataIntegrityViolationException ex) {
			// 이미지를 확인한 뒤 저장하기 전에 정리 작업이 AI 생성 이미지를 지우면(ROC-303) 외래 키에 걸린다. 없는 이미지와 같은 400이다.
			if (UniqueConstraints.isViolated(ex, IMAGE_FOREIGN_KEY)) {
				throw invalidInput(List.of(field("mainProductImageId", IMAGE_NOT_FOUND)));
			}
			throw ex;
		}
		draft.revisionSaved(revision);
		// 금지어가 있어도 저장은 성공한다(201). 진열 요청이 최신 수정본의 최신 검사로 막는다.
		ProductCheck check = this.checkService.checkAndSave(revision);
		return new SavedRevision(revision, check);
	}

	/**
	 * 토큰 기업의 등록 건 목록. 값 형식이 틀리면 틀린 항목을 모두 {@code details.fields}에 담아 400 {@code INVALID_INPUT}.
	 * @param cursor 이전 응답의 nextCursor. 비어 있으면 처음부터
	 * @param size 1~100, 비어 있으면 20
	 * @param status draft·pending·approved·rejected 중 하나, 비어 있으면 전체
	 */
	@Transactional(readOnly = true)
	public DraftPage list(AuthenticatedAccount account, String cursor, String size, String status) {
		UUID companyId = Ownership.requireCompany(account);
		List<Map<String, String>> invalid = new ArrayList<>();

		ProductDraftCursor after = null;
		if (!isBlank(cursor)) {
			after = ProductDraftCursor.decode(cursor).orElse(null);
			if (after == null) {
				invalid.add(field("cursor", "커서 값이 올바르지 않습니다."));
			}
		}
		int pageSize = DEFAULT_PAGE_SIZE;
		if (!isBlank(size)) {
			pageSize = parsePageSize(size.strip());
			if (pageSize == 0) {
				invalid.add(field("size", "size는 1~" + MAX_PAGE_SIZE + " 사이 정수로 입력해 주세요."));
			}
		}
		String statusFilter = isBlank(status) ? null : status;
		if (statusFilter != null && !ProductDraft.STATUSES.contains(statusFilter)) {
			invalid.add(field("status", "status는 draft·pending·approved·rejected 중 하나로 입력해 주세요."));
		}
		if (!invalid.isEmpty()) {
			throw invalidInput(invalid);
		}

		// 한 행 더 읽어 다음 페이지가 있는지 본다.
		List<ProductDraftListItem> rows = this.listQuery.find(companyId, statusFilter, after, pageSize + 1);
		if (rows.size() <= pageSize) {
			return new DraftPage(rows, null);
		}
		List<ProductDraftListItem> items = rows.subList(0, pageSize);
		ProductDraftListItem last = items.get(items.size() - 1);
		return new DraftPage(List.copyOf(items), new ProductDraftCursor(last.updatedAt(), last.id()).encode());
	}

	/**
	 * 자사 등록 건 상세: 최신 수정본(없으면 {@code null}), 그 수정본의 최신 문구 검사(없으면 {@code null}), 심사 기록(최근 것부터).
	 */
	@Transactional(readOnly = true)
	public DraftDetail detail(AuthenticatedAccount account, UUID productDraftId) {
		ProductDraft draft = this.drafts.findById(productDraftId)
			.orElseThrow(() -> new BusinessException(ErrorCode.DRAFT_NOT_FOUND));
		// 응답에 쓸 데이터를 더 읽기 전에 확인한다.
		Ownership.requireOwnedBy(account, draft.getCompanyId());

		ProductRevision latest = Optional.ofNullable(draft.getLatestProductRevisionId())
			.flatMap(this.revisions::findById)
			.orElse(null);
		ProductCheck latestCheck = (latest != null)
				? this.checks.findFirstByProductRevisionIdOrderByCheckedAtDescIdDesc(latest.getId()).orElse(null)
				: null;
		List<ProductReview> history = this.reviews.findByProductDraftIdOrderBySubmittedAtDescIdDesc(draft.getId());
		return new DraftDetail(draft, latest, latestCheck, history);
	}

	private RevisionContent validate(UUID companyId, RevisionInput input) {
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
		if (isAbsent(input.totalAmount())) {
			missing.add(field("totalAmount", ProductInputRules.TOTAL_AMOUNT_REQUIRED));
		}
		if (isBlank(input.unitLabel())) {
			missing.add(field("unitLabel", ProductInputRules.UNIT_LABEL_REQUIRED));
		}
		if (isBlank(input.keyFeatures())) {
			missing.add(field("keyFeatures", ProductInputRules.KEY_FEATURES_REQUIRED));
		}
		if (isBlank(input.description())) {
			missing.add(field("description", "상품 상세 설명을 입력해 주세요."));
		}
		if (isBlank(input.mainProductImageId())) {
			missing.add(field("mainProductImageId", "대표 이미지를 선택해 주세요."));
		}
		if (!missing.isEmpty()) {
			throw ProductInputRules.requiredFieldMissing(missing);
		}

		// 소수(100.9, 1e2)·문자열("100")을 정수로 바꾸지 않는다. 잘라서 저장하면 기업이 입력한 가격과 달라진다.
		List<Map<String, String>> invalidNumbers = new ArrayList<>();
		if (!input.categoryId().isInt()) {
			invalidNumbers.add(field("categoryId", ProductInputRules.CATEGORY_NOT_INTEGER));
		}
		if (!input.price().isInt()) {
			invalidNumbers.add(field("price", ProductInputRules.PRICE_NOT_INTEGER));
		}
		// 전체 중량은 가격과 같은 단계에서 형식만 본다. 0 이하도 여기서 거른다(가격의 INVALID_TEST_PRICE 같은 별도 코드는 없다).
		Optional<BigDecimal> totalAmount = ProductInputRules.parseTotalAmount(input.totalAmount());
		if (totalAmount.isEmpty()) {
			invalidNumbers.add(field("totalAmount", ProductInputRules.TOTAL_AMOUNT_INVALID));
		}
		if (!invalidNumbers.isEmpty()) {
			throw invalidInput(invalidNumbers);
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

		List<Map<String, String>> invalid = new ArrayList<>();
		Optional<Category> category = this.categories.findById(categoryId);
		ProductInputRules.categoryProblem(category).ifPresent((reason) -> invalid.add(field("categoryId", reason)));
		Optional<UUID> imageId = usableImageId(companyId, input.mainProductImageId().strip());
		if (imageId.isEmpty()) {
			invalid.add(field("mainProductImageId", IMAGE_NOT_FOUND));
		}
		if (!invalid.isEmpty()) {
			throw invalidInput(invalid);
		}

		// 핵심 특징·상품 상세 설명도 앞뒤 공백만 뺀다. 길이 상한은 두지 않는다(ROC-172, 공통 ADR-033).
		// 중량 단위는 받지 않고 고른 세부 카테고리의 단위를 복사한다(ROC-180).
		return new RevisionContent(input.name().strip(), categoryId, price, totalAmount.get(),
				category.get().getAmountUnit(), input.unitLabel().strip(), input.keyFeatures().strip(), keywords,
				input.description().strip(), imageId.get());
	}

	/**
	 * 토큰 기업이 올린 이미지만 쓸 수 있다. 형식이 틀린 ID, 없는 이미지, 다른 기업 이미지, 운영 제작 이미지(companyId NULL)는
	 * 모두 같은 "없는 이미지"로 응답해 다른 기업 이미지가 있는지 드러내지 않는다.
	 */
	private Optional<UUID> usableImageId(UUID companyId, String rawImageId) {
		UUID imageId;
		try {
			imageId = UUID.fromString(rawImageId);
		}
		catch (IllegalArgumentException ex) {
			return Optional.empty();
		}
		return this.images.findById(imageId)
			.map(ProductImage::getCompanyId)
			.filter(companyId::equals)
			.map((owner) -> imageId);
	}

	/** 1~MAX_PAGE_SIZE 정수면 그 값, 아니면 0. 운영자 심사 목록(ProductReviewService)도 같은 규칙을 쓴다. */
	static int parsePageSize(String size) {
		try {
			int value = Integer.parseInt(size);
			return (value >= 1 && value <= MAX_PAGE_SIZE) ? value : 0;
		}
		catch (NumberFormatException ex) {
			return 0;
		}
	}

	/**
	 * DB 시계(clock_timestamp). 등록 건의 createdAt·updatedAt과 수정본 createdAt을 모두 같은 시계로 매겨 목록 정렬이
	 * 저장 순서와 맞게 한다. now()는 트랜잭션 시작 시각이라 잠금을 기다린 저장이 앞선 저장보다 이른 시각을 받을 수 있어 쓰지 않는다.
	 */
	private Instant databaseNow() {
		Timestamp now = this.jdbc.queryForObject("select clock_timestamp()", Timestamp.class);
		return Objects.requireNonNull(now).toInstant();
	}

	private static BusinessException invalidInput(List<Map<String, String>> fields) {
		return ProductInputRules.invalidInput(fields);
	}

	private static Map<String, String> field(String name, String reason) {
		return ProductInputRules.field(name, reason);
	}

	private static boolean isBlank(String value) {
		return ProductInputRules.isBlank(value);
	}

	private static boolean isAbsent(JsonNode value) {
		return ProductInputRules.isAbsent(value);
	}

	/**
	 * 수정본 저장 요청 값. 검증 전이라 모두 비어 있을 수 있다.
	 * <ul>
	 * <li>{@code categoryId}·{@code price}는 JSON 값 그대로({@link JsonNode}) 받는다. 숫자 필드로 받으면 Jackson이 소수를 잘라
	 * 정수로 바꾸거나(100.9 → 100) 형식 오류를 소유 확인보다 먼저 응답하기 때문이다.</li>
	 * <li>{@code totalAmount}도 JSON 값 그대로 받되, 숫자는 double을 거치지 않고 입력한 글자 그대로의 소수로 읽는다
	 * ({@link ExactDecimalNodeDeserializer}). double로 읽으면 소수 셋째 자리 이상이 사라지거나 큰 값이 무한대가 된다.</li>
	 * <li>대표 이미지 ID는 형식이 틀려도 "없는 이미지"로 안내하려고 문자열로 받는다.</li>
	 * <li>예전 필드 {@code companyDescription}은 없앴다(ROC-172). 보내도 다른 알 수 없는 필드처럼 무시한다.</li>
	 * <li>중량 단위 {@code amountUnit}은 받지 않는다(카테고리 단위를 복사, ROC-180). 보내도 다른 알 수 없는 필드처럼 무시한다.</li>
	 * </ul>
	 */
	public record RevisionInput(String name, JsonNode categoryId, JsonNode price,
			@JsonDeserialize(using = ExactDecimalNodeDeserializer.class) JsonNode totalAmount, String unitLabel,
			String keyFeatures, List<String> keywords, String description, String mainProductImageId) {

		static final RevisionInput EMPTY = new RevisionInput(null, null, null, null, null, null, null, null, null);

	}

	/** 저장한 수정본과 그 수정본의 문구 검사 결과. */
	public record SavedRevision(ProductRevision revision, ProductCheck check) {
	}

	public record DraftPage(List<ProductDraftListItem> items, String nextCursor) {
	}

	public record DraftDetail(ProductDraft draft, ProductRevision latestRevision, ProductCheck latestCheck,
			List<ProductReview> reviews) {
	}

}
