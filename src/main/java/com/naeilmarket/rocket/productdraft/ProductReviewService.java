package com.naeilmarket.rocket.productdraft;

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
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService.Outcome;
import com.naeilmarket.rocket.common.idempotency.IdempotentRequestType;
import com.naeilmarket.rocket.common.persistence.UniqueConstraints;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.company.Company;
import com.naeilmarket.rocket.company.CompanyRepository;
import com.naeilmarket.rocket.product.Product;
import com.naeilmarket.rocket.product.ProductRepository;
import com.naeilmarket.rocket.productdraft.ProductReviewListQuery.Row;

/**
 * 진열 요청(기업)과 운영자 심사 목록·상세·승인(API 명세서 §6·§7, ADR-009·ADR-012, ADR
 * 2026-10-29-product-review-submit-approve).
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>테스트 상품은 운영자 승인 때만 진열 상품(product)이 생긴다(BR-002, AC-07). 승인 전 등록 건에는 product 행이 없다.</li>
 * <li>진열 상품에는 회사명·사업자등록번호를 옮기지 않는다(BR-003). 소유 기업 ID만 남는다.</li>
 * <li>진열 요청 확인 순서: 등록 건 없음(404) → 다른 기업(403) → Idempotency-Key 헤더(400) → 같은 키 재생 → 상태 조건.</li>
 * <li>최신 수정본의 문구 검사 pass 조건(400 {@code CONTENT_CHECK_FAILED})은 ROC-129에서 붙인다. 지금은 검사하지 않는다.</li>
 * <li>반려와 반려된 등록 건의 재요청은 ROC-130에서 붙인다.</li>
 * </ul>
 */
@Service
public class ProductReviewService {

	/** 진열 요청 응답의 안내 문구(API 명세서 §6). */
	static final String SUBMIT_MESSAGE = "운영자 승인 후 장보기에 진열됩니다.";

	// V1 마이그레이션의 부분 유일 인덱스: 등록 건마다 심사 대기 1개
	private static final String ONE_PENDING_INDEX = "productReviewOnePending";

	private final ProductDraftRepository drafts;

	private final ProductRevisionRepository revisions;

	private final ProductReviewRepository reviews;

	private final ProductCheckRepository checks;

	private final ProductReviewListQuery listQuery;

	private final ProductRepository products;

	private final CompanyRepository companies;

	private final IdempotencyService idempotency;

	private final JdbcTemplate jdbc;

	public ProductReviewService(ProductDraftRepository drafts, ProductRevisionRepository revisions,
			ProductReviewRepository reviews, ProductCheckRepository checks, ProductReviewListQuery listQuery,
			ProductRepository products, CompanyRepository companies, IdempotencyService idempotency,
			JdbcTemplate jdbc) {
		this.drafts = drafts;
		this.revisions = revisions;
		this.reviews = reviews;
		this.checks = checks;
		this.listQuery = listQuery;
		this.products = products;
		this.companies = companies;
		this.idempotency = idempotency;
		this.jdbc = jdbc;
	}

	/**
	 * 자사 등록 건의 최신 수정본으로 진열 요청(심사 대기)을 만든다. 같은 Idempotency-Key로 다시 요청하면 새 심사를 만들지 않고
	 * 처음 만든 심사를 돌려준다.
	 * @param idempotencyKeyHeader {@link IdempotencyService#header}. 소유 확인 뒤에 읽는다
	 * @throws BusinessException 404 {@code DRAFT_NOT_FOUND}, 403 {@code FORBIDDEN_COMPANY}, 400 {@code INVALID_INPUT}(헤더),
	 * 409 {@code CONFLICT}(같은 키로 다른 등록 건, 승인·반려된 등록 건), 409 {@code REVIEW_ALREADY_PENDING}, 400
	 * {@code NO_REVISION}
	 */
	@Transactional
	public Submitted submit(AuthenticatedAccount account, UUID productDraftId,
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
	 * 운영자 심사 상세: 심사 대상 수정본 전체, 대표 이미지 메타데이터, 그 수정본의 최신 문구 검사(없으면 {@code null}), 이 등록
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
		// 이미지 엔티티는 업로드(ROC-121)에서 바뀌는 중이라 여기서는 필요한 컬럼만 직접 읽는다.
		ImageInfo image = this.jdbc.queryForObject("""
				select id, "mimeType", "byteSize" from "productImage" where id = ?
				""", (rs, rowNum) -> new ImageInfo(rs.getObject("id", UUID.class), rs.getString("mimeType"),
				rs.getInt("byteSize")), revision.getMainProductImageId());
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
			// 첫 승인만 다룬다. 재승인(이미 진열 상품이 있는 등록 건)은 지금 흐름상 생기지 않는다(진열 중 수정은 ROC-132).
			throw new BusinessException(ErrorCode.CONFLICT);
		}
		ProductRevision revision = this.revisions.findById(review.getProductRevisionId()).orElseThrow();

		Instant now = databaseNow();
		// 심사 대상 수정본의 값을 그대로 옮긴다. 소개문이 비어 있으면 기업이 쓴 상품 설명을 쓴다(08).
		String description = isBlank(revision.getDescription()) ? revision.getCompanyDescription()
				: revision.getDescription();
		Product product = this.products.saveAndFlush(Product.listUpcoming(draft.getCompanyId(),
				revision.getCategoryId(), revision.getName(), revision.getPrice(), revision.getUnitLabel(),
				description, revision.getKeywords(), revision.getMainProductImageId(), revision.getId(), now));
		review.approve(operatorId, now);
		draft.approved(product.getId(), now);
		return new Approved(review, draft, product);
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
		switch (draft.getStatus()) {
			case ProductDraft.STATUS_PENDING -> throw new BusinessException(ErrorCode.REVIEW_ALREADY_PENDING);
			// 승인된 등록 건은 진열 중이라 다시 요청할 수 없다(BR-018). 반려된 등록 건의 재요청은 ROC-130에서 연다.
			case ProductDraft.STATUS_APPROVED, ProductDraft.STATUS_REJECTED ->
				throw new BusinessException(ErrorCode.CONFLICT);
			default -> {
				// draft만 진열 요청할 수 있다.
			}
		}
		if (draft.getLatestProductRevisionId() == null) {
			throw new BusinessException(ErrorCode.NO_REVISION);
		}
		// 필수 정보·대표 이미지는 수정본 저장 때 이미 강제된다. 최신 수정본의 최신 문구 검사가 pass인지(AC-06,
		// CONTENT_CHECK_FAILED)는 문구 검사(ROC-129)를 붙일 때 여기서 확인한다. 지금은 검사하지 않는다.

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

	public record ImageInfo(UUID id, String mimeType, int byteSize) {
	}

	public record ReviewDetail(ProductReview review, Company company, ProductRevision revision, ImageInfo image,
			ProductCheck latestCheck, List<ProductReview> history) {
	}

	public record Approved(ProductReview review, ProductDraft draft, Product product) {
	}

}
