package com.naeilmarket.rocket.productdraft;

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
 * 상품 등록 건("productDraft"). 상품 페이지 작성부터 승인까지의 등록 건이고, 소유 기업은 {@link #getCompanyId()}다.
 * 내용(상품명·가격 등)은 {@link ProductRevision}에 저장할 때마다 새 행으로 쌓고, 등록 건은 최신 수정본만 가리킨다.
 */
@Entity
@Table(name = "productDraft")
public class ProductDraft {

	/** 화면 진입 경로: 아이디어 분석을 거쳐 왔는지 / 바로 만들기인지. */
	static final Set<String> ENTRY_PATHS = Set.of("analysis", "direct");

	/** 요청 전 / 승인 대기 / 승인 / 반려. */
	static final Set<String> STATUSES = Set.of("draft", "pending", "approved", "rejected");

	static final String STATUS_DRAFT = "draft";

	static final String STATUS_PENDING = "pending";

	static final String STATUS_APPROVED = "approved";

	static final String STATUS_REJECTED = "rejected";

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(nullable = false, updatable = false)
	private UUID companyId;

	@Column(nullable = false, updatable = false)
	private String entryPath;

	@Column(nullable = false)
	private String status;

	// 첫 수정본 저장 전에만 NULL
	private UUID latestProductRevisionId;

	// 승인 때 만든 진열 상품. 첫 승인 전이면 NULL
	private UUID productId;

	@Column(nullable = false, updatable = false)
	private Instant createdAt;

	// 목록 정렬·커서 기준. 수정본을 저장하면 그 수정본의 저장 시각으로 바꾼다.
	@Column(nullable = false)
	private Instant updatedAt;

	protected ProductDraft() {
	}

	ProductDraft(UUID companyId, String entryPath, Instant now) {
		this.companyId = companyId;
		this.entryPath = entryPath;
		this.status = STATUS_DRAFT;
		this.createdAt = now;
		this.updatedAt = now;
	}

	void revisionSaved(ProductRevision revision) {
		this.latestProductRevisionId = revision.getId();
		this.updatedAt = revision.getCreatedAt();
	}

	/** 진열 요청을 받아 승인 대기로 바꾼다. */
	void submitted(Instant submittedAt) {
		this.status = STATUS_PENDING;
		this.updatedAt = submittedAt;
	}

	/** 운영자 승인으로 진열 상품이 생겼다. */
	void approved(UUID productId, Instant approvedAt) {
		this.status = STATUS_APPROVED;
		this.productId = productId;
		this.updatedAt = approvedAt;
	}

	public UUID getId() {
		return this.id;
	}

	public UUID getCompanyId() {
		return this.companyId;
	}

	public String getEntryPath() {
		return this.entryPath;
	}

	public String getStatus() {
		return this.status;
	}

	public UUID getLatestProductRevisionId() {
		return this.latestProductRevisionId;
	}

	public UUID getProductId() {
		return this.productId;
	}

	public Instant getCreatedAt() {
		return this.createdAt;
	}

	public Instant getUpdatedAt() {
		return this.updatedAt;
	}

}
