package com.naeilmarket.rocket.productdraft;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.productdraft.ProductDraftService.DraftDetail;
import com.naeilmarket.rocket.productdraft.ProductDraftService.DraftPage;
import com.naeilmarket.rocket.productdraft.ProductDraftService.RevisionInput;

/**
 * 상품 등록 건 API(API 명세서 §6). 기업만 부른다(경로 규칙 {@code /product-drafts/**}). 자사 등록 건인지는 서비스가
 * 토큰의 기업 ID로 확인한다. 입력 검증은 항목별 오류 코드가 정해져 있어 Bean Validation이 아니라 서비스에서 한다.
 */
@RestController
@RequestMapping("/api/v1/product-drafts")
public class ProductDraftController {

	private final ProductDraftService service;

	public ProductDraftController(ProductDraftService service) {
		this.service = service;
	}

	// 본문이 없으면 entryPath가 없는 것으로 보고 INVALID_ENTRY_PATH로 응답한다.
	@PostMapping
	public ResponseEntity<DraftCreatedResponse> create(@RequestBody(required = false) CreateDraftRequest request,
			@AuthenticationPrincipal AuthenticatedAccount account) {
		ProductDraft draft = this.service.create(account, (request != null) ? request.entryPath() : null);
		return ResponseEntity.status(HttpStatus.CREATED).body(DraftCreatedResponse.from(draft));
	}

	@GetMapping
	public DraftListResponse list(@RequestParam(required = false) String cursor,
			@RequestParam(required = false) String size, @RequestParam(required = false) String status,
			@AuthenticationPrincipal AuthenticatedAccount account) {
		DraftPage page = this.service.list(account, cursor, size, status);
		return new DraftListResponse(page.items(), page.nextCursor());
	}

	@GetMapping("/{productDraftId}")
	public DraftDetailResponse detail(@PathVariable UUID productDraftId,
			@AuthenticationPrincipal AuthenticatedAccount account) {
		return DraftDetailResponse.from(this.service.detail(account, productDraftId));
	}

	// 본문이 없으면 모든 필수값이 빠진 것으로 본다. 소유 확인이 입력 검증보다 먼저다.
	@PostMapping("/{productDraftId}/revisions")
	public ResponseEntity<RevisionSavedResponse> saveRevision(@PathVariable UUID productDraftId,
			@RequestBody(required = false) RevisionInput request, @AuthenticationPrincipal AuthenticatedAccount account) {
		ProductRevision revision = this.service.saveRevision(account, productDraftId, request);
		return ResponseEntity.status(HttpStatus.CREATED).body(RevisionSavedResponse.from(revision));
	}

	public record CreateDraftRequest(String entryPath) {
	}

	public record DraftCreatedResponse(UUID id, String entryPath, String status, UUID latestProductRevisionId,
			UUID productId, Instant createdAt) {

		static DraftCreatedResponse from(ProductDraft draft) {
			return new DraftCreatedResponse(draft.getId(), draft.getEntryPath(), draft.getStatus(),
					draft.getLatestProductRevisionId(), draft.getProductId(), draft.getCreatedAt());
		}

	}

	/**
	 * 수정본 저장 응답. {@code productCheck}는 문구 검사(ROC-129)를 붙이기 전까지 항상 {@code null}이다.
	 */
	public record RevisionSavedResponse(UUID id, int revisionNo, ProductCheckResponse productCheck,
			Instant createdAt) {

		static RevisionSavedResponse from(ProductRevision revision) {
			return new RevisionSavedResponse(revision.getId(), revision.getRevisionNo(), null, revision.getCreatedAt());
		}

	}

	public record DraftListResponse(List<ProductDraftListItem> items, String nextCursor) {
	}

	public record DraftDetailResponse(UUID id, String entryPath, String status, UUID productId,
			RevisionResponse latestRevision, ProductCheckResponse latestProductCheck, List<ReviewResponse> reviews,
			Instant updatedAt) {

		static DraftDetailResponse from(DraftDetail detail) {
			ProductDraft draft = detail.draft();
			return new DraftDetailResponse(draft.getId(), draft.getEntryPath(), draft.getStatus(), draft.getProductId(),
					(detail.latestRevision() != null) ? RevisionResponse.from(detail.latestRevision()) : null,
					(detail.latestCheck() != null) ? ProductCheckResponse.from(detail.latestCheck()) : null,
					detail.reviews().stream().map(ReviewResponse::from).toList(), draft.getUpdatedAt());
		}

	}

	public record RevisionResponse(UUID id, int revisionNo, String name, Integer categoryId, int price,
			String unitLabel, String companyDescription, List<String> keywords, String description,
			UUID mainProductImageId, Instant createdAt) {

		static RevisionResponse from(ProductRevision revision) {
			return new RevisionResponse(revision.getId(), revision.getRevisionNo(), revision.getName(),
					revision.getCategoryId(), revision.getPrice(), revision.getUnitLabel(),
					revision.getCompanyDescription(), revision.getKeywords(), revision.getDescription(),
					revision.getMainProductImageId(), revision.getCreatedAt());
		}

	}

	public record ProductCheckResponse(String result, List<Map<String, Object>> hits, Instant checkedAt) {

		static ProductCheckResponse from(ProductCheck check) {
			return new ProductCheckResponse(check.getResult(), check.getHits(), check.getCheckedAt());
		}

	}

	// 반려 사유는 기업 화면에 그대로 보여 준다(08).
	public record ReviewResponse(UUID id, String status, String reason, Instant submittedAt, Instant reviewedAt) {

		static ReviewResponse from(ProductReview review) {
			return new ReviewResponse(review.getId(), review.getStatus(), review.getReason(), review.getSubmittedAt(),
					review.getReviewedAt());
		}

	}

}
