package com.naeilmarket.rocket.productimage;

import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

/**
 * 상품 이미지("productImage"). 파일은 오브젝트 저장소에 두고 DB에는 경로와 메타데이터만 둔다.
 * 지금은 수정본의 대표 이미지 확인용으로 읽기만 한다. 업로드(행 생성)는 ROC-121에서 붙인다.
 */
@Entity
@Table(name = "productImage")
@Immutable
public class ProductImage {

	@Id
	private UUID id;

	// 올린 기업. 운영자 제작 이미지(internal)는 NULL이다.
	private UUID companyId;

	@Column(nullable = false)
	private String imageType;

	protected ProductImage() {
	}

	public UUID getId() {
		return this.id;
	}

	public UUID getCompanyId() {
		return this.companyId;
	}

	public String getImageType() {
		return this.imageType;
	}

}
