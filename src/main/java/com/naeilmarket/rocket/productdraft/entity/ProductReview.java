package com.naeilmarket.rocket.productdraft.entity;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 운영자 심사("productReview"). 진열 요청 1건과 그 결과. 반려 사유는 기업 화면에 그대로 보여 준다(08).
 * 진열 요청 때 pending으로 만들고, 운영자 승인 때 approved(ROC-114), 반려 때 사유와 함께 rejected(ROC-130)로 바꾼다.
 * 심사 대기(pending)는 등록 건마다 하나만 허용한다(부분 유일 인덱스 {@code productReviewOnePending}).
 */
@Entity
@Table(name = "productReview")
public class ProductReview {

	/** 심사 대기 / 승인 / 반려. productDraft.status와 같은 값이다. */
	public static final Set<String> STATUSES = Set.of("pending", "approved", "rejected");

	public static final String STATUS_PENDING = "pending";

	public static final String STATUS_APPROVED = "approved";

	public static final String STATUS_REJECTED = "rejected";

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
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

	/**
	 * 진열 요청. 심사 대상은 요청 시점의 최신 수정본이다.
	 */
	public ProductReview(UUID productDraftId, UUID productRevisionId, Instant submittedAt) {
		this.productDraftId = productDraftId;
		this.productRevisionId = productRevisionId;
		this.submittedAt = submittedAt;
		this.status = STATUS_PENDING;
	}

	public boolean isPending() {
		return STATUS_PENDING.equals(this.status);
	}

	public void approve(UUID operatorId, Instant reviewedAt) {
		this.status = STATUS_APPROVED;
		this.operatorId = operatorId;
		this.reviewedAt = reviewedAt;
	}

	/**
	 * @param reason 앞뒤 공백을 지운 사유. DB CHECK로 rejected에는 사유가 있어야 한다
	 */
	public void reject(UUID operatorId, String reason, Instant reviewedAt) {
		this.status = STATUS_REJECTED;
		this.reason = reason;
		this.operatorId = operatorId;
		this.reviewedAt = reviewedAt;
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
