package com.naeilmarket.rocket.productdraft.controller;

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
import com.naeilmarket.rocket.productdraft.dto.CreateDraftRequest;
import com.naeilmarket.rocket.productdraft.dto.DraftCreatedResponse;
import com.naeilmarket.rocket.productdraft.dto.DraftDetailResponse;
import com.naeilmarket.rocket.productdraft.dto.DraftListResponse;
import com.naeilmarket.rocket.productdraft.dto.RevisionSavedResponse;
import com.naeilmarket.rocket.productdraft.dto.SubmitResponse;
import com.naeilmarket.rocket.productdraft.entity.ProductDraft;
import com.naeilmarket.rocket.productdraft.service.ProductDraftService;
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

}
