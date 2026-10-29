package com.naeilmarket.rocket.productdraft.controller;

import java.time.Instant;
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
import com.naeilmarket.rocket.company.entity.Company;
import com.naeilmarket.rocket.productdraft.controller.ProductDraftController.ProductCheckResponse;
import com.naeilmarket.rocket.productdraft.controller.ProductDraftController.RevisionResponse;
import com.naeilmarket.rocket.productdraft.entity.ProductReview;
import com.naeilmarket.rocket.productdraft.service.ProductReviewService;
import com.naeilmarket.rocket.productdraft.service.ProductReviewService.Approved;
import com.naeilmarket.rocket.productdraft.service.ProductReviewService.ImageInfo;
import com.naeilmarket.rocket.productdraft.service.ProductReviewService.ReviewDetail;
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

	public record ReviewListResponse(List<ReviewListItem> items, String nextCursor) {
	}

	public record ReviewListItem(UUID id, CompanySummary company, String productName, String status,
			Instant submittedAt) {
	}

	public record CompanySummary(UUID id, String name) {

		static CompanySummary from(Company company) {
			return new CompanySummary(company.getId(), company.getName());
		}

	}

	/**
	 * 심사 상세. 명세(§7)에 응답 예시가 없어 정한 모양이다(ADR 2026-10-29-product-review-submit-approve).
	 * {@code mainProductImage}의 URL은 이미지 저장소 URL 규칙(ROC-121)이 생긴 뒤에 붙인다.
	 */
	public record ReviewDetailResponse(UUID id, String status, Instant submittedAt, Instant reviewedAt,
			String reason, CompanySummary company, UUID productDraftId, RevisionResponse revision,
			ImageResponse mainProductImage, ProductCheckResponse latestProductCheck, List<HistoryItem> history) {

		static ReviewDetailResponse from(ReviewDetail detail) {
			ProductReview review = detail.review();
			return new ReviewDetailResponse(review.getId(), review.getStatus(), review.getSubmittedAt(),
					review.getReviewedAt(), review.getReason(), CompanySummary.from(detail.company()),
					review.getProductDraftId(), RevisionResponse.from(detail.revision()),
					ImageResponse.from(detail.image()),
					(detail.latestCheck() != null) ? ProductCheckResponse.from(detail.latestCheck()) : null,
					detail.history().stream().map(HistoryItem::from).toList());
		}

	}

	public record ImageResponse(UUID id, String mimeType, int byteSize) {

		static ImageResponse from(ImageInfo image) {
			return new ImageResponse(image.id(), image.mimeType(), image.byteSize());
		}

	}

	public record HistoryItem(UUID id, String status, String reason, Instant submittedAt, Instant reviewedAt) {

		static HistoryItem from(ProductReview review) {
			return new HistoryItem(review.getId(), review.getStatus(), review.getReason(), review.getSubmittedAt(),
					review.getReviewedAt());
		}

	}

	/**
	 * 승인 응답(API 명세서 §7). {@code listedAt}은 진열 시각 = 반응 수집 시작일이다.
	 */
	public record ApproveResponse(UUID productReviewId, String status, String productDraftStatus, UUID productId,
			Instant listedAt) {

		static ApproveResponse from(Approved approved) {
			return new ApproveResponse(approved.review().getId(), approved.review().getStatus(),
					approved.draft().getStatus(), approved.product().getId(), approved.product().getListedAt());
		}

	}

}
