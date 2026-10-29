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

	public boolean isLeaf() {
		return this.depth == LEAF_DEPTH;
	}

}
