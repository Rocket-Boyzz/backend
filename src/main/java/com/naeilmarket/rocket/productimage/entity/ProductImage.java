package com.naeilmarket.rocket.productimage.entity;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.hibernate.annotations.Generated;

import org.springframework.data.domain.Persistable;

/**
 * 상품 이미지("productImage"). 파일은 오브젝트 저장소에 두고 DB에는 경로·형식·크기만 둔다(ADR-020).
 * 기업 업로드는 {@link com.naeilmarket.rocket.productimage.service.ProductImageService}가, AI 생성 이미지(generated)는 대표 이미지 생성의 작업 조회 후처리({@code imagegeneration.service.ImageDraftResultHandler})가 만든다. 한 번 저장한 행은 고치지 않는다(모든 컬럼 updatable=false).
 * {@code @Immutable}(읽기 전용 엔티티)이면 INSERT 뒤 DB가 매긴 createdAt을 읽어 오지 못해(Hibernate 잠금 오류) 쓰지 않는다.
 *
 * <p>
 * ID는 저장소 경로(storageKey)에 들어가 파일을 먼저 올린 뒤 행을 만들기 때문에 애플리케이션이 정한다. 그래서
 * {@link Persistable}로 새 행임을 알려 Spring Data가 SELECT 없이 INSERT하게 한다.
 */
@Entity
@Table(name = "productImage")
public class ProductImage implements Persistable<UUID> {

	/** 기업이 올린 이미지. 운영 제작 이미지는 {@code internal}(companyId NULL). */
	static final String TYPE_UPLOAD = "upload";

	/** 기업이 상품 정보로 AI에게 만들게 한 이미지(ROC-303). companyId는 요청 기업이다. */
	static final String TYPE_GENERATED = "generated";

	@Id
	private UUID id;

	// 올린 기업. 운영자 제작 이미지(internal)는 NULL이다.
	@Column(updatable = false)
	private UUID companyId;

	@Column(nullable = false, updatable = false)
	private String imageType;

	@Column(nullable = false, updatable = false)
	private String storageKey;

	@Column(nullable = false, updatable = false)
	private String mimeType;

	@Column(nullable = false, updatable = false)
	private int byteSize;

	// DB 기본값(now())으로 매기고 INSERT 결과에서 읽어 온다.
	@Generated
	@Column(insertable = false, updatable = false)
	private Instant createdAt;

	@Transient
	private boolean isNew;

	protected ProductImage() {
	}

	public static ProductImage upload(UUID id, UUID companyId, String storageKey, String mimeType, int byteSize) {
		ProductImage image = new ProductImage();
		image.id = id;
		image.companyId = companyId;
		image.imageType = TYPE_UPLOAD;
		image.storageKey = storageKey;
		image.mimeType = mimeType;
		image.byteSize = byteSize;
		image.isNew = true;
		return image;
	}

	/** AI가 만든 이미지(대표 이미지 생성, ROC-303). 요청 기업의 자산이라 기존 소유 검사를 그대로 통과한다. */
	public static ProductImage generated(UUID id, UUID companyId, String storageKey, String mimeType, int byteSize) {
		ProductImage image = upload(id, companyId, storageKey, mimeType, byteSize);
		image.imageType = TYPE_GENERATED;
		return image;
	}

	@PostLoad
	@PostPersist
	void markNotNew() {
		this.isNew = false;
	}

	@Override
	public UUID getId() {
		return this.id;
	}

	@Override
	public boolean isNew() {
		return this.isNew;
	}

	public UUID getCompanyId() {
		return this.companyId;
	}

	public String getImageType() {
		return this.imageType;
	}

	public String getStorageKey() {
		return this.storageKey;
	}

	public String getMimeType() {
		return this.mimeType;
	}

	public int getByteSize() {
		return this.byteSize;
	}

	public Instant getCreatedAt() {
		return this.createdAt;
	}

}
