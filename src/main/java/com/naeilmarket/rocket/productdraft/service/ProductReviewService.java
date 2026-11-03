package com.naeilmarket.rocket.productdraft.service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService.Outcome;
import com.naeilmarket.rocket.common.idempotency.IdempotentRequestType;
import com.naeilmarket.rocket.common.persistence.UniqueConstraints;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.company.entity.Company;
import com.naeilmarket.rocket.company.persistence.CompanyRepository;
import com.naeilmarket.rocket.product.entity.Product;
import com.naeilmarket.rocket.product.persistence.ProductRepository;
import com.naeilmarket.rocket.productdraft.entity.ProductCheck;
import com.naeilmarket.rocket.productdraft.entity.ProductDraft;
import com.naeilmarket.rocket.productdraft.entity.ProductReview;
import com.naeilmarket.rocket.productdraft.entity.ProductRevision;
import com.naeilmarket.rocket.productdraft.persistence.ProductCheckRepository;
import com.naeilmarket.rocket.productdraft.persistence.ProductDraftCursor;
import com.naeilmarket.rocket.productdraft.persistence.ProductDraftRepository;
import com.naeilmarket.rocket.productdraft.persistence.ProductReviewListQuery;
import com.naeilmarket.rocket.productdraft.persistence.ProductReviewListQuery.Row;
import com.naeilmarket.rocket.productdraft.persistence.ProductReviewRepository;
import com.naeilmarket.rocket.productdraft.persistence.ProductRevisionRepository;
import com.naeilmarket.rocket.productimage.entity.ProductImage;
import com.naeilmarket.rocket.productimage.persistence.ProductImageRepository;
import com.naeilmarket.rocket.productimage.storage.ImageStorage;

/**
 * 진열 요청(기업)과 운영자 심사 목록·상세·승인·반려(API 명세서 §6·§7, ADR-009·ADR-012, ADR
 * 2026-10-29-product-review-submit-approve).
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>테스트 상품은 운영자 승인 때만 진열 상품(product)이 생긴다(BR-002, AC-07). 승인 전 등록 건에는 product 행이 없다.</li>
 * <li>진열 상품에는 회사명·사업자등록번호를 옮기지 않는다(BR-003). 소유 기업 ID만 남는다.</li>
 * <li>진열 요청 확인 순서: 등록 건 없음(404) → 다른 기업(403) → Idempotency-Key 헤더(400) → 같은 키 재생 → 상태 조건(409: 승인된
 * 등록 건 {@code PRODUCT_LISTED}, 심사 대기 {@code REVIEW_ALREADY_PENDING}, 반려된 심사의 대상 수정본이 아직 최신 {@code CONFLICT}) →
 * 수정본 없음(400 {@code NO_REVISION}) → 필수 정보·대표 이미지(400 {@code REQUIRED_FIELD_MISSING}) → 최신 수정본의 최신 문구 검사가
 * pass가 아님(400 {@code CONTENT_CHECK_FAILED}, ADR-017·AC-06, ADR 2026-10-29-content-check).</li>
 * <li>반려는 사유(앞뒤 공백 제거, 1~500자)와 함께 기록한다. 반려된 등록 건은 반려된 심사의 대상 수정본 이후에 저장한 수정본이
 * 최신이면(심사 대기 중에 저장한 것 포함) 다시 진열 요청할 수 있고, 그 수정본도 위 조건을 모두 거친다(ROC-130).
 * 재요청에는 새 Idempotency-Key가 필요하다(반려 전 키는 처음 응답을 재생한다).</li>
 * </ul>
 */
@Service
public class ProductReviewService {

	/** 진열 요청 응답의 안내 문구(API 명세서 §6). */
	public static final String SUBMIT_MESSAGE = "운영자 승인 후 장보기에 진열됩니다.";

	// V1 마이그레이션의 부분 유일 인덱스: 등록 건마다 심사 대기 1개
	private static final String ONE_PENDING_INDEX = "productReviewOnePending";

	/** 반려 사유 최대 길이(앞뒤 공백을 지운 뒤, 코드 포인트). */
	static final int MAX_REASON_LENGTH = 500;

	private final ProductDraftRepository drafts;

	private final ProductRevisionRepository revisions;

	private final ProductReviewRepository reviews;

	private final ProductCheckRepository checks;

	private final ProductReviewListQuery listQuery;

	private final ProductRepository products;

	private final CompanyRepository companies;

	private final IdempotencyService idempotency;

	private final ProductCheckService checkService;

	private final ProductImageRepository images;

	private final ImageStorage imageStorage;

	private final TransactionTemplate transactions;

	private final JdbcTemplate jdbc;

	public ProductReviewService(ProductDraftRepository drafts, ProductRevisionRepository revisions,
			ProductReviewRepository reviews, ProductCheckRepository checks, ProductReviewListQuery listQuery,
			ProductRepository products, CompanyRepository companies, IdempotencyService idempotency,
			ProductCheckService checkService, ProductImageRepository images, ImageStorage imageStorage,
			PlatformTransactionManager transactionManager, JdbcTemplate jdbc) {
		this.drafts = drafts;
		this.revisions = revisions;
		this.reviews = reviews;
		this.checks = checks;
		this.listQuery = listQuery;
		this.products = products;
		this.companies = companies;
		this.idempotency = idempotency;
		this.checkService = checkService;
		this.images = images;
		this.imageStorage = imageStorage;
		this.transactions = new TransactionTemplate(transactionManager);
		this.jdbc = jdbc;
	}

	/**
	 * 자사 등록 건의 최신 수정본으로 진열 요청(심사 대기)을 만든다. 같은 Idempotency-Key로 다시 요청하면 새 심사를 만들지 않고
	 * 처음 만든 심사를 돌려준다.
	 * @param idempotencyKeyHeader {@link IdempotencyService#header}. 소유 확인 뒤에 읽는다
	 * @throws BusinessException 404 {@code DRAFT_NOT_FOUND}, 403 {@code FORBIDDEN_COMPANY}, 400 {@code INVALID_INPUT}(헤더),
	 * 409 {@code CONFLICT}(같은 키로 다른 등록 건, 반려된 심사의 대상 수정본이 아직 최신인 등록 건), 409 {@code PRODUCT_LISTED}(승인된 등록 건), 409
	 * {@code REVIEW_ALREADY_PENDING}, 400
	 * {@code NO_REVISION}, 400 {@code REQUIRED_FIELD_MISSING}, 400 {@code CONTENT_CHECK_FAILED}
	 */
	public Submitted submit(AuthenticatedAccount account, UUID productDraftId,
			Supplier<String> idempotencyKeyHeader) {
		// 검사 행이 없는 최신 수정본(ROC-129 이전에 저장된 것)은 먼저 검사해 결과 행을 따로 커밋한다. 진열 요청이 실패(fail)로
		// 롤백돼도 검사 기록은 남는다. 같은 트랜잭션 안에서 새 트랜잭션(REQUIRES_NEW)을 열면 연결을 두 개 잡아 풀이 고갈될 수 있어
		// 차례로 실행한다.
		this.transactions.executeWithoutResult((status) -> checkLatestRevisionIfUnchecked(account, productDraftId));
		return Objects.requireNonNull(
				this.transactions.execute((status) -> doSubmit(account, productDraftId, idempotencyKeyHeader)));
	}

	/**
	 * 자사 등록 건의 최신 수정본에 문구 검사 행이 없으면 검사해 남긴다. 없는 등록 건·다른 기업의 등록 건·진열된 등록 건이면 아무것도 하지
	 * 않는다(그 오류는 이어지는 진열 요청 단계가 404·403·409로 응답한다).
	 */
	private void checkLatestRevisionIfUnchecked(AuthenticatedAccount account, UUID productDraftId) {
		// 같은 등록 건의 진열 요청과 줄을 세워 검사 행이 겹쳐 생기지 않게 한다.
		ProductDraft draft = this.drafts.findByIdForUpdate(productDraftId).orElse(null);
		// 소유 판정은 다음 단계의 Ownership.requireOwnedBy와 같은 규칙(isOwnedBy)이다. 여기서는 오류를 내지 않고 건너뛴다.
		if (draft == null || !Ownership.isOwnedBy(account, draft.getCompanyId())
				|| draft.getLatestProductRevisionId() == null) {
			return;
		}
		// 진열된 등록 건은 다음 단계가 409 PRODUCT_LISTED로 막으므로 검사 행을 남기지 않는다(진열 중 재심사 없음, BR-018).
		if (draft.isListed()) {
			return;
		}
		UUID revisionId = draft.getLatestProductRevisionId();
		if (this.checks.findFirstByProductRevisionIdOrderByCheckedAtDescIdDesc(revisionId).isPresent()) {
			return;
		}
		this.checkService.checkAndSave(this.revisions.findById(revisionId).orElseThrow());
	}

	/**
	 * 진열 요청 본 단계(호출한 쪽 트랜잭션 안). 첫 단계를 건너뛴 경우(방어 코드)를 테스트에서 직접 부르려고 public이다(ROC-152로 테스트가 controller 패키지로 옮겨 감).
	 * 업무 코드에서는 첫 단계를 거치는 {@link #submit}만 부른다.
	 */
	public Submitted doSubmit(AuthenticatedAccount account, UUID productDraftId,
			Supplier<String> idempotencyKeyHeader) {
		// 행 잠금으로 읽어 같은 등록 건의 진열 요청을 줄 세운다. 뒤의 요청은 앞의 요청이 커밋한 상태를 본다.
		ProductDraft draft = this.drafts.findByIdForUpdate(productDraftId)
			.orElseThrow(() -> new BusinessException(ErrorCode.DRAFT_NOT_FOUND));
		Ownership.requireOwnedBy(account, draft.getCompanyId());
		String key = IdempotencyService.requireKey(idempotencyKeyHeader);

		// 요청 본문이 없어 요청 대상(등록 건)만으로 같은 요청인지 가린다. 같은 키를 다른 등록 건에 쓰면 409.
		String requestHash = IdempotencyService.hash("POST", "/api/v1/product-drafts/{productDraftId}/submit",
				draft.getId().toString());
		Outcome outcome = this.idempotency.execute(account, IdempotentRequestType.PRODUCT_SUBMIT, key, requestHash,
				() -> createPendingReview(draft));
		return new Submitted(outcome.resourceId(), draft.getId(), outcome.replayed());
	}

	/**
	 * 운영자 심사 목록. 값 형식이 틀리면 틀린 항목을 모두 {@code details.fields}에 담아 400 {@code INVALID_INPUT}.
	 * @param status pending·approved·rejected 중 하나, 비어 있으면 전체
	 * @param companyId 기업 ID(uuid), 비어 있으면 전체
	 * @param cursor 이전 응답의 nextCursor. 비어 있으면 처음부터
	 * @param size 1~100, 비어 있으면 20
	 */
	@Transactional(readOnly = true)
	public ReviewPage list(AuthenticatedAccount account, String status, String companyId, String cursor,
			String size) {
		Ownership.requireOperator(account);
		List<Map<String, String>> invalid = new ArrayList<>();

		String statusFilter = isBlank(status) ? null : status;
		if (statusFilter != null && !ProductReview.STATUSES.contains(statusFilter)) {
			invalid.add(field("status", "status는 pending·approved·rejected 중 하나로 입력해 주세요."));
		}
		UUID companyFilter = null;
		if (!isBlank(companyId)) {
			try {
				companyFilter = UUID.fromString(companyId.strip());
			}
			catch (IllegalArgumentException ex) {
				invalid.add(field("companyId", "companyId는 기업 ID(uuid)로 입력해 주세요."));
			}
		}
		ProductDraftCursor after = null;
		if (!isBlank(cursor)) {
			after = ProductDraftCursor.decode(cursor).orElse(null);
			if (after == null) {
				invalid.add(field("cursor", "커서 값이 올바르지 않습니다."));
			}
		}
		int pageSize = ProductDraftService.DEFAULT_PAGE_SIZE;
		if (!isBlank(size)) {
			pageSize = ProductDraftService.parsePageSize(size.strip());
			if (pageSize == 0) {
				invalid.add(field("size", "size는 1~" + ProductDraftService.MAX_PAGE_SIZE + " 사이 정수로 입력해 주세요."));
			}
		}
		if (!invalid.isEmpty()) {
			throw new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
					Map.of("fields", invalid));
		}

		// 한 행 더 읽어 다음 페이지가 있는지 본다.
		List<Row> rows = this.listQuery.find(statusFilter, companyFilter, after, pageSize + 1);
		if (rows.size() <= pageSize) {
			return new ReviewPage(rows, null);
		}
		List<Row> items = List.copyOf(rows.subList(0, pageSize));
		Row last = items.get(items.size() - 1);
		// 커서 형식은 등록 건 목록과 같다(ProductDraftCursor 재사용, 시각 자리에 submittedAt). 공통 형식은 ROC-14.
		return new ReviewPage(items, new ProductDraftCursor(last.submittedAt(), last.id()).encode());
	}

	/**
	 * 운영자 심사 상태별 건수(ROC-176). 목록과 같은 기준(productReview.status)으로 세고, 심사가 없는 상태는 0이다.
	 */
	@Transactional(readOnly = true)
	public ReviewCounts counts(AuthenticatedAccount account) {
		Ownership.requireOperator(account);
		Map<String, Long> counts = this.listQuery.countByStatus();
		return new ReviewCounts(counts.getOrDefault(ProductReview.STATUS_PENDING, 0L),
				counts.getOrDefault(ProductReview.STATUS_APPROVED, 0L),
				counts.getOrDefault(ProductReview.STATUS_REJECTED, 0L));
	}

	/**
	 * 운영자 심사 상세: 심사 대상 수정본 전체, 대표 이미지 메타데이터와 공개 주소, 그 수정본의 최신 문구 검사(없으면 {@code null}), 이 등록
	 * 건의 이전 심사 이력(이 심사보다 먼저 제출된 것, 최근 것부터).
	 * @throws BusinessException 심사가 없으면 404 {@code NOT_FOUND}
	 */
	@Transactional(readOnly = true)
	public ReviewDetail detail(AuthenticatedAccount account, UUID productReviewId) {
		Ownership.requireOperator(account);
		ProductReview review = this.reviews.findById(productReviewId)
			.orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
		ProductDraft draft = this.drafts.findById(review.getProductDraftId()).orElseThrow();
		Company company = this.companies.findById(draft.getCompanyId()).orElseThrow();
		ProductRevision revision = this.revisions.findById(review.getProductRevisionId()).orElseThrow();
		// 필요한 컬럼만 직접 읽는다. 공개 주소는 업로드 응답과 같은 규칙(ImageStorage.publicUrl)으로 응답할 때 만든다(ROC-175).
		ImageInfo image = this.jdbc.queryForObject("""
				select id, "mimeType", "byteSize", "storageKey" from "productImage" where id = ?
				""", (rs, rowNum) -> new ImageInfo(rs.getObject("id", UUID.class), rs.getString("mimeType"),
				rs.getInt("byteSize"), this.imageStorage.publicUrl(rs.getString("storageKey"))),
				revision.getMainProductImageId());
		ProductCheck latestCheck = this.checks.findFirstByProductRevisionIdOrderByCheckedAtDescIdDesc(revision.getId())
			.orElse(null);
		List<ProductReview> history = this.reviews.findByProductDraftIdOrderBySubmittedAtDescIdDesc(draft.getId())
			.stream()
			.filter((other) -> isSubmittedBefore(other, review))
			.toList();
		return new ReviewDetail(review, company, revision, image, latestCheck, history);
	}

	/**
	 * 심사 대기 중인 진열 요청을 승인하고 진열 상품을 만든다(첫 승인).
	 * @throws BusinessException 심사가 없으면 404 {@code NOT_FOUND}, 대기 중이 아니면 409 {@code REVIEW_ALREADY_DECIDED},
	 * 등록 건이 pending이 아니거나 이미 진열 상품이 있으면 409 {@code CONFLICT}
	 */
	@Transactional
	public Approved approve(AuthenticatedAccount account, UUID productReviewId) {
		UUID operatorId = Ownership.requireOperator(account);
		// 행 잠금으로 읽어 같은 심사의 동시 승인을 줄 세운다. 뒤의 승인은 approved로 바뀐 행을 읽고 409가 된다.
		ProductReview review = this.reviews.findByIdForUpdate(productReviewId)
			.orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
		if (!review.isPending()) {
			throw new BusinessException(ErrorCode.REVIEW_ALREADY_DECIDED);
		}
		ProductDraft draft = this.drafts.findByIdForUpdate(review.getProductDraftId()).orElseThrow();
		if (!ProductDraft.STATUS_PENDING.equals(draft.getStatus()) || draft.getProductId() != null) {
			// 대기 중인 심사의 등록 건은 언제나 pending이고 진열 상품이 없다. 어긋난 데이터(직접 수정 등)로 진열하지 않게 막는다.
			// 첫 승인만 다룬다. 재승인(이미 진열 상품이 있는 등록 건)은 지금 흐름상 생기지 않는다(승인된 등록 건은 진열 요청이 409 PRODUCT_LISTED, ROC-132).
			throw new BusinessException(ErrorCode.CONFLICT);
		}
		ProductRevision revision = this.revisions.findById(review.getProductRevisionId()).orElseThrow();

		Instant now = databaseNow();
		// 심사 대상 수정본의 값을 그대로 옮긴다. 상품 상세 설명은 필수라 대체 규칙이 없고, 핵심 특징은 옮기지 않는다(ROC-172).
		// 전체 중량·단위도 그대로 옮긴다(ROC-180). V8 전 수정본으로 이미 심사 대기 중이던 건은 둘 다 NULL로 진열된다.
		Product product = this.products.saveAndFlush(Product.listUpcoming(draft.getCompanyId(),
				revision.getCategoryId(), revision.getName(), revision.getPrice(), revision.getTotalAmount(),
				revision.getAmountUnit(), revision.getUnitLabel(), revision.getDescription(), revision.getKeywords(),
				revision.getMainProductImageId(), revision.getId(), now));
		review.approve(operatorId, now);
		draft.approved(product.getId(), now);
		return new Approved(review, draft, product);
	}

	/**
	 * 심사 대기 중인 진열 요청을 사유와 함께 반려한다. 사유는 앞뒤 공백을 지워 저장하고 기업 화면에 그대로 보인다(§7). 확인 순서는
	 * 승인과 같고 사유 검사만 심사 조회보다 앞이다.
	 * @throws BusinessException 사유가 비었으면 400 {@code REASON_REQUIRED}, 500자를 넘으면 400 {@code INVALID_INPUT}(fields
	 * reason), 심사가 없으면 404 {@code NOT_FOUND}, 대기 중이 아니면 409 {@code REVIEW_ALREADY_DECIDED}, 등록 건이 pending이
	 * 아니거나 진열 상품이 있으면 409 {@code CONFLICT}
	 */
	@Transactional
	public Rejected reject(AuthenticatedAccount account, UUID productReviewId, String reason) {
		UUID operatorId = Ownership.requireOperator(account);
		String normalizedReason = requireReason(reason);
		// 잠금 순서는 승인과 같다(심사 → 등록 건). 같은 심사의 승인·반려가 겹쳐도 하나만 처리되고 교착이 생기지 않는다.
		ProductReview review = this.reviews.findByIdForUpdate(productReviewId)
			.orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
		if (!review.isPending()) {
			throw new BusinessException(ErrorCode.REVIEW_ALREADY_DECIDED);
		}
		ProductDraft draft = this.drafts.findByIdForUpdate(review.getProductDraftId()).orElseThrow();
		if (!ProductDraft.STATUS_PENDING.equals(draft.getStatus()) || draft.getProductId() != null) {
			// 승인과 같은 방어 코드: 대기 중인 심사의 등록 건은 언제나 pending이고 진열 상품이 없다.
			throw new BusinessException(ErrorCode.CONFLICT);
		}

		Instant now = databaseNow();
		review.reject(operatorId, normalizedReason, now);
		draft.rejected(now);
		return new Rejected(review, draft);
	}

	/**
	 * 앞뒤 공백을 지운 반려 사유. 길이는 코드 포인트로 센다(이모지 하나도 1자).
	 */
	private static String requireReason(String reason) {
		String stripped = (reason != null) ? reason.strip() : "";
		if (stripped.isEmpty()) {
			throw new BusinessException(ErrorCode.REASON_REQUIRED);
		}
		if (stripped.codePointCount(0, stripped.length()) > MAX_REASON_LENGTH) {
			throw new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
					Map.of("fields", List.of(field("reason", "반려 사유는 " + MAX_REASON_LENGTH + "자 이내로 입력해 주세요."))));
		}
		return stripped;
	}

	/**
	 * 목록 정렬(submittedAt 내림차순, 같으면 id 내림차순)에서 {@code other}가 {@code review}보다 뒤, 즉 먼저 제출된 심사인지.
	 */
	private static boolean isSubmittedBefore(ProductReview other, ProductReview review) {
		int bySubmittedAt = other.getSubmittedAt().compareTo(review.getSubmittedAt());
		// UUID.compareTo는 부호 있는 비교라 PostgreSQL uuid 순서(바이트 순)와 다르다. 소문자 hex 문자열 비교가 PostgreSQL과 같다.
		return bySubmittedAt < 0
				|| (bySubmittedAt == 0 && other.getId().toString().compareTo(review.getId().toString()) < 0);
	}

	/**
	 * 진열 요청 조건을 확인하고 심사 대기를 만든다. 등록 건 행을 잠근 상태에서 부른다.
	 */
	private UUID createPendingReview(ProductDraft draft) {
		// 승인된 등록 건은 진열 중이라 재심사하지 않는다(BR-018). 수정본 저장과 같은 코드로 응답해 프론트가 같은 안내를 쓴다.
		// 같은 키 재요청은 이 작업 전에 재생되므로 승인 뒤에도 처음 응답(201)을 받는다.
		if (draft.isListed()) {
			throw new BusinessException(ErrorCode.PRODUCT_LISTED);
		}
		switch (draft.getStatus()) {
			case ProductDraft.STATUS_PENDING -> throw new BusinessException(ErrorCode.REVIEW_ALREADY_PENDING);
			case ProductDraft.STATUS_REJECTED -> requireRevisedSinceLastReview(draft);
			default -> {
				// draft는 그대로 아래 조건을 거친다.
			}
		}
		if (draft.getLatestProductRevisionId() == null) {
			throw new BusinessException(ErrorCode.NO_REVISION);
		}
		ProductRevision revision = this.revisions.findById(draft.getLatestProductRevisionId()).orElseThrow();
		requireSubmittableContent(draft, revision);
		// 검사 행은 수정본 저장 때나 submit 첫 단계에서 생긴다. 첫 단계 커밋과 이 트랜잭션의 등록 건 잠금 사이에 API 밖 경로(DB 직접
		// 수정 등)로 검사 없는 수정본이 최신이 되면 여기서 검사한다(방어 코드). 이때 fail 검사 행은 진열 요청과 함께 롤백된다.
		ProductCheck check = this.checks.findFirstByProductRevisionIdOrderByCheckedAtDescIdDesc(revision.getId())
			.orElseGet(() -> this.checkService.checkAndSave(revision));
		if (!check.isPass()) {
			// 업무 오류라 멱등 기록도 롤백된다. 고친 수정본을 저장한 뒤 같은 키로 다시 요청하면 다시 실행한다.
			throw new BusinessException(ErrorCode.CONTENT_CHECK_FAILED, ErrorCode.CONTENT_CHECK_FAILED.message(),
					Map.of("hits", check.getHits()));
		}

		Instant now = databaseNow();
		ProductReview review;
		try {
			review = this.reviews
				.saveAndFlush(new ProductReview(draft.getId(), draft.getLatestProductRevisionId(), now));
		}
		catch (DataIntegrityViolationException ex) {
			// 등록 건 상태와 심사 기록이 어긋나도 심사 대기는 하나만 남는다(마지막 방어선).
			if (UniqueConstraints.isViolated(ex, ONE_PENDING_INDEX)) {
				throw new BusinessException(ErrorCode.REVIEW_ALREADY_PENDING);
			}
			throw ex;
		}
		draft.submitted(now);
		return review.getId();
	}

	/**
	 * 반려된 등록 건은 반려된 심사의 대상 수정본 이후에 저장한 수정본이 최신일 때만 다시 진열 요청할 수 있다(ROC-130). 심사 대기 중에
	 * 저장한 수정본도 반려된 내용과 다르므로 받는다. 가장 최근 심사(반려된 심사)의 대상 수정본이 지금도 최신 수정본이면 같은 내용으로
	 * 다시 심사받는 것이라 409 {@code CONFLICT}다. 심사 기록이 없는 반려 등록 건(어긋난 데이터)도
	 * 고친 내용인지 알 수 없어 같은 409로 막는다. 등록 건 행을 잠근 상태에서 부른다.
	 */
	private void requireRevisedSinceLastReview(ProductDraft draft) {
		UUID lastReviewedRevisionId = this.reviews.findFirstByProductDraftIdOrderBySubmittedAtDescIdDesc(draft.getId())
			.map(ProductReview::getProductRevisionId)
			.orElse(null);
		if (lastReviewedRevisionId == null || lastReviewedRevisionId.equals(draft.getLatestProductRevisionId())) {
			throw new BusinessException(ErrorCode.CONFLICT);
		}
	}

	/**
	 * 필수 정보·대표 이미지를 한 번 더 확인한다(AC-06, FR-017·BR-017). 수정본 저장 때 이미 강제하지만, 저장 뒤 바뀐 데이터나 다른
	 * 경로로 들어온 수정본으로 진열 요청되지 않게 막는다. 빠진 항목을 모두 {@code details.fields}에 담는다.
	 */
	private void requireSubmittableContent(ProductDraft draft, ProductRevision revision) {
		List<Map<String, String>> missing = new ArrayList<>();
		if (isBlank(revision.getName())) {
			missing.add(field("name", "상품명을 입력해 주세요."));
		}
		// V8 전에 저장한 수정본은 전체 중량이 없다. 다시 저장해야 진열 요청할 수 있다(ROC-180). 단위는 DB 짝 CHECK로 함께 있다.
		if (revision.getTotalAmount() == null) {
			missing.add(field("totalAmount", "전체 중량을 입력해 주세요."));
		}
		if (isBlank(revision.getUnitLabel())) {
			missing.add(field("unitLabel", "용량/구성을 입력해 주세요."));
		}
		if (isBlank(revision.getKeyFeatures())) {
			missing.add(field("keyFeatures", "핵심 특징을 입력해 주세요."));
		}
		if (isBlank(revision.getDescription())) {
			missing.add(field("description", "상품 상세 설명을 입력해 주세요."));
		}
		// 이미지 행이 없거나 이 등록 건 기업이 올린 이미지가 아니면(운영 제작 이미지 포함) 유효한 대표 이미지가 없는 것으로 본다.
		boolean hasOwnImage = this.images.findById(revision.getMainProductImageId())
			.map(ProductImage::getCompanyId)
			.filter(draft.getCompanyId()::equals)
			.isPresent();
		if (!hasOwnImage) {
			missing.add(field("mainProductImageId", "대표 이미지를 선택해 주세요."));
		}
		if (!missing.isEmpty()) {
			throw new BusinessException(ErrorCode.REQUIRED_FIELD_MISSING, ErrorCode.REQUIRED_FIELD_MISSING.message(),
					Map.of("fields", missing));
		}
	}

	/**
	 * DB 시계(clock_timestamp). 등록 건·수정본과 같은 시계로 매긴다(ProductDraftService와 같은 이유: now()는 트랜잭션 시작
	 * 시각이라 잠금을 기다린 요청이 앞선 요청보다 이른 시각을 받을 수 있다).
	 */
	private Instant databaseNow() {
		Timestamp now = this.jdbc.queryForObject("select clock_timestamp()", Timestamp.class);
		return Objects.requireNonNull(now).toInstant();
	}

	private static Map<String, String> field(String name, String reason) {
		return Map.of("field", name, "reason", reason);
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

	/**
	 * @param replayed 같은 Idempotency-Key의 재요청이라 처음 결과를 돌려주는 경우 {@code true}
	 */
	public record Submitted(UUID productReviewId, UUID productDraftId, boolean replayed) {
	}

	public record ReviewPage(List<Row> items, String nextCursor) {
	}

	public record ReviewCounts(long pending, long approved, long rejected) {
	}

	public record ImageInfo(UUID id, String mimeType, int byteSize, String url) {
	}

	public record ReviewDetail(ProductReview review, Company company, ProductRevision revision, ImageInfo image,
			ProductCheck latestCheck, List<ProductReview> history) {
	}

	public record Approved(ProductReview review, ProductDraft draft, Product product) {
	}

	public record Rejected(ProductReview review, ProductDraft draft) {
	}

}
