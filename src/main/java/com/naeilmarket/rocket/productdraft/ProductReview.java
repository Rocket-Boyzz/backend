package com.naeilmarket.rocket.productdraft;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 운영자 심사("productReview"). 진열 요청 1건과 그 결과. 반려 사유는 기업 화면에 그대로 보여 준다(08).
 * 지금은 등록 건 상세에서 읽기만 한다. 진열 요청·심사(행 생성·상태 변경)는 ROC-114에서 붙인다.
 */
@Entity
@Table(name = "productReview")
public class ProductReview {

	@Id
	private UUID id;

	@Column(nullable = false, updatable = false)
	private UUID productDraftId;

	@Column(nullable = false, updatable = false)
	private UUID productRevisionId;

	@Column(nullable = false, updatable = false)
	private Instant submittedAt;

	@Column(nullable = false)
	private String status;

	private String reason;

	private UUID operatorId;

	private Instant reviewedAt;

	protected ProductReview() {
	}

	public UUID getId() {
		return this.id;
	}

	public UUID getProductDraftId() {
		return this.productDraftId;
	}

	public UUID getProductRevisionId() {
		return this.productRevisionId;
	}

	public Instant getSubmittedAt() {
		return this.submittedAt;
	}

	public String getStatus() {
		return this.status;
	}

	public String getReason() {
		return this.reason;
	}

	public UUID getOperatorId() {
		return this.operatorId;
	}

	public Instant getReviewedAt() {
		return this.reviewedAt;
	}

}
