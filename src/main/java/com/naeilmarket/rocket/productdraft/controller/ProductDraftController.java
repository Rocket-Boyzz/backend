package com.naeilmarket.rocket.productdraft.controller;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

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

import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.productdraft.dto.ProductDraftListItem;
import com.naeilmarket.rocket.productdraft.entity.ProductCheck;
import com.naeilmarket.rocket.productdraft.entity.ProductDraft;
import com.naeilmarket.rocket.productdraft.entity.ProductReview;
import com.naeilmarket.rocket.productdraft.entity.ProductRevision;
import com.naeilmarket.rocket.productdraft.service.ProductDraftService;
import com.naeilmarket.rocket.productdraft.service.ProductDraftService.DraftDetail;
import com.naeilmarket.rocket.productdraft.service.ProductDraftService.DraftPage;
import com.naeilmarket.rocket.productdraft.service.ProductDraftService.RevisionInput;
import com.naeilmarket.rocket.productdraft.service.ProductDraftService.SavedRevision;
import com.naeilmarket.rocket.productdraft.service.ProductReviewService;
import com.naeilmarket.rocket.productdraft.service.ProductReviewService.Submitted;

/**
 * 상품 등록 건 API(API 명세서 §6). 기업만 부른다(경로 규칙 {@code /product-drafts/**}). 자사 등록 건인지는 서비스가
 * 토큰의 기업 ID로 확인한다. 입력 검증은 항목별 오류 코드가 정해져 있어 Bean Validation이 아니라 서비스에서 한다.
 */
@RestController
@RequestMapping("/api/v1/product-drafts")
public class ProductDraftController {

	private final ProductDraftService service;

	private final ProductReviewService reviewService;

	public ProductDraftController(ProductDraftService service, ProductReviewService reviewService) {
		this.service = service;
		this.reviewService = reviewService;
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
		SavedRevision saved = this.service.saveRevision(account, productDraftId, request);
		return ResponseEntity.status(HttpStatus.CREATED).body(RevisionSavedResponse.from(saved));
	}

	// Idempotency-Key 헤더는 여기서 읽지 않고 서비스가 소유 확인 뒤에 읽는다. @RequestHeader로 받으면 헤더 누락·거부된 값의
	// 오류가 404·403보다 먼저 나간다. 같은 키의 재요청도 처음과 같은 201과 같은 본문이다
	// (ADR 2026-10-29-product-review-submit-approve).
	@PostMapping("/{productDraftId}/submit")
	public ResponseEntity<SubmitResponse> submit(@PathVariable UUID productDraftId, HttpServletRequest request,
			@AuthenticationPrincipal AuthenticatedAccount account) {
		Submitted submitted = this.reviewService.submit(account, productDraftId, IdempotencyService.header(request));
		return ResponseEntity.status(HttpStatus.CREATED).body(SubmitResponse.from(submitted));
	}

	public record CreateDraftRequest(String entryPath) {
	}

	/**
	 * 진열 요청 응답(API 명세서 §6). 진열 요청이 만든 심사 대기의 결과라 {@code status}는 언제나 {@code pending}이다. 같은 키로
	 * 다시 요청하면 그 사이 심사가 끝났어도 처음 응답을 그대로 준다. 현재 상태는 등록 건 상세로 확인한다.
	 */
	public record SubmitResponse(UUID productReviewId, UUID productDraftId, String status, String message) {

		static SubmitResponse from(Submitted submitted) {
			return new SubmitResponse(submitted.productReviewId(), submitted.productDraftId(),
					ProductReview.STATUS_PENDING, ProductReviewService.SUBMIT_MESSAGE);
		}

	}

	public record DraftCreatedResponse(UUID id, String entryPath, String status, UUID latestProductRevisionId,
			UUID productId, Instant createdAt) {

		static DraftCreatedResponse from(ProductDraft draft) {
			return new DraftCreatedResponse(draft.getId(), draft.getEntryPath(), draft.getStatus(),
					draft.getLatestProductRevisionId(), draft.getProductId(), draft.getCreatedAt());
		}

	}

	/**
	 * 수정본 저장 응답. {@code productCheck}는 이번 저장 때 실행한 문구 검사 결과다(금지어가 있으면 {@code fail}이어도 201).
	 */
	public record RevisionSavedResponse(UUID id, int revisionNo, ProductCheckResponse productCheck,
			Instant createdAt) {

		static RevisionSavedResponse from(SavedRevision saved) {
			ProductRevision revision = saved.revision();
			return new RevisionSavedResponse(revision.getId(), revision.getRevisionNo(),
					ProductCheckResponse.from(saved.check()), revision.getCreatedAt());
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
