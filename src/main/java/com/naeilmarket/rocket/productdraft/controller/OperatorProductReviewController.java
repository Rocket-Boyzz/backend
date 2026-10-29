package com.naeilmarket.rocket.productdraft.controller;

import java.util.List;
import java.util.UUID;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.productdraft.dto.ApproveResponse;
import com.naeilmarket.rocket.productdraft.dto.CompanySummary;
import com.naeilmarket.rocket.productdraft.dto.ReviewDetailResponse;
import com.naeilmarket.rocket.productdraft.dto.ReviewListItem;
import com.naeilmarket.rocket.productdraft.dto.ReviewListResponse;
import com.naeilmarket.rocket.productdraft.service.ProductReviewService;
import com.naeilmarket.rocket.productdraft.service.ProductReviewService.ReviewPage;

/**
 * 운영자 진열 심사 API(API 명세서 §7). 운영자만 부른다(경로 규칙 {@code /operator/**}). 반려(reject)는 ROC-130에서 붙인다.
 * 회사명은 운영자 화면에만 보인다(08). 사업자등록번호는 싣지 않는다.
 */
@RestController
@RequestMapping("/api/v1/operator/product-reviews")
public class OperatorProductReviewController {

	private final ProductReviewService service;

	public OperatorProductReviewController(ProductReviewService service) {
		this.service = service;
	}

	@GetMapping
	public ReviewListResponse list(@RequestParam(required = false) String status,
			@RequestParam(required = false) String companyId, @RequestParam(required = false) String cursor,
			@RequestParam(required = false) String size, @AuthenticationPrincipal AuthenticatedAccount account) {
		ReviewPage page = this.service.list(account, status, companyId, cursor, size);
		List<ReviewListItem> items = page.items()
			.stream()
			.map((row) -> new ReviewListItem(row.id(), new CompanySummary(row.companyId(), row.companyName()),
					row.productName(), row.status(), row.submittedAt()))
			.toList();
		return new ReviewListResponse(items, page.nextCursor());
	}

	@GetMapping("/{productReviewId}")
	public ReviewDetailResponse detail(@PathVariable UUID productReviewId,
			@AuthenticationPrincipal AuthenticatedAccount account) {
		return ReviewDetailResponse.from(this.service.detail(account, productReviewId));
	}

	@PostMapping("/{productReviewId}/approve")
	public ApproveResponse approve(@PathVariable UUID productReviewId,
			@AuthenticationPrincipal AuthenticatedAccount account) {
		return ApproveResponse.from(this.service.approve(account, productReviewId));
	}

}
