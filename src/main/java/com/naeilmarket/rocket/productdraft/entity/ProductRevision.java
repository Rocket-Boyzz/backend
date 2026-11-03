package com.naeilmarket.rocket.productdraft.entity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 상품 페이지 수정본("productRevision"). 저장할 때마다 새 행을 추가하는 불변 기록이다(ADR-006).
 * {@link Immutable}이라 한 번 저장한 행은 Hibernate가 UPDATE하지 않는다.
 */
@Entity
@Table(name = "productRevision")
@Immutable
public class ProductRevision {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(nullable = false)
	private UUID productDraftId;

	// 등록 건 안의 수정 순번(1부터). 등록 건 행을 잠근 상태에서 매긴다.
	@Column(nullable = false)
	private int revisionNo;

	@Column(nullable = false)
	private String name;

	@Column(nullable = false)
	private Integer categoryId;

	@Column(nullable = false)
	private int price;

	@Column(nullable = false)
	private String unitLabel;

	// 핵심 특징(필수, 자유 텍스트). 진열 상품에는 옮기지 않는다(ROC-172, 공통 ADR-033).
	@Column(nullable = false)
	private String keyFeatures;

	// PostgreSQL text[]
	@JdbcTypeCode(SqlTypes.ARRAY)
	@Column(nullable = false)
	private List<String> keywords;

	// 상품 상세 설명(필수). 승인되면 그대로 product.description이 된다.
	@Column(nullable = false)
	private String description;

	@Column(nullable = false)
	private UUID mainProductImageId;

	@Column(nullable = false)
	private Instant createdAt;

	protected ProductRevision() {
	}

	public ProductRevision(UUID productDraftId, int revisionNo, RevisionContent content, Instant createdAt) {
		this.productDraftId = productDraftId;
		this.revisionNo = revisionNo;
		this.name = content.name();
		this.categoryId = content.categoryId();
		this.price = content.price();
		this.unitLabel = content.unitLabel();
		this.keyFeatures = content.keyFeatures();
		this.keywords = List.copyOf(content.keywords());
		this.description = content.description();
		this.mainProductImageId = content.mainProductImageId();
		this.createdAt = createdAt;
	}

	public UUID getId() {
		return this.id;
	}

	public UUID getProductDraftId() {
		return this.productDraftId;
	}

	public int getRevisionNo() {
		return this.revisionNo;
	}

	public String getName() {
		return this.name;
	}

	public Integer getCategoryId() {
		return this.categoryId;
	}

	public int getPrice() {
		return this.price;
	}

	public String getUnitLabel() {
		return this.unitLabel;
	}

	public String getKeyFeatures() {
		return this.keyFeatures;
	}

	public List<String> getKeywords() {
		return this.keywords;
	}

	public String getDescription() {
		return this.description;
	}

	public UUID getMainProductImageId() {
		return this.mainProductImageId;
	}

	public Instant getCreatedAt() {
		return this.createdAt;
	}

	/**
	 * 검증을 마친 수정본 내용.
	 */
	public record RevisionContent(String name, Integer categoryId, int price, String unitLabel, String keyFeatures,
			List<String> keywords, String description, UUID mainProductImageId) {
	}

}
