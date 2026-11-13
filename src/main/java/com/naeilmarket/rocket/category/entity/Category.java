package com.naeilmarket.rocket.category.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

/**
 * 카테고리(category). 대분류(1) → 중분류(2) → 세부 카테고리(3) 3단 트리. 행은 운영자가 넣고 이 서버는 읽기만 한다.
 * 수정본·상품의 {@code categoryId}는 세부 카테고리여야 한다(08).
 */
@Entity
@Table(name = "category")
@Immutable
public class Category {

	/** 세부 카테고리(소분류)의 depth. 가격 통계와 상품 비교의 기준이다. */
	public static final short LEAF_DEPTH = 3;

	@Id
	private Integer id;

	private Integer parentCategoryId;

	@Column(nullable = false)
	private short depth;

	@Column(nullable = false)
	private String name;

	@Column(nullable = false)
	private boolean isOpen;

	/** 같은 부모 안의 표시 순서(기본 0). */
	@Column(nullable = false)
	private short sortOrder;

	/** 네이버 쇼핑인사이트 분야 코드. 카테고리를 찾는 키라 비울 수 없고 겹칠 수 없다(V11, ROC-227, ADR-032). */
	@Column(nullable = false, unique = true)
	private String naverCategoryCode;

	/**
	 * 세부 카테고리의 중량 단위 {@code g}·{@code ml}(V8, ROC-180). 수정본을 저장할 때 이 값을 수정본 {@code amountUnit}으로 복사한다.
	 */
	@Column(nullable = false)
	private String amountUnit;

	protected Category() {
	}

	public Integer getId() {
		return this.id;
	}

	public Integer getParentCategoryId() {
		return this.parentCategoryId;
	}

	public short getDepth() {
		return this.depth;
	}

	public String getName() {
		return this.name;
	}

	public boolean isOpen() {
		return this.isOpen;
	}

	public short getSortOrder() {
		return this.sortOrder;
	}

	public String getNaverCategoryCode() {
		return this.naverCategoryCode;
	}

	public String getAmountUnit() {
		return this.amountUnit;
	}

	public boolean isLeaf() {
		return this.depth == LEAF_DEPTH;
	}

}
