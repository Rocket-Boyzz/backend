package com.naeilmarket.rocket.category.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import com.naeilmarket.rocket.category.entity.Category;

/**
 * 카테고리 목록 항목(API 명세서 §5, ROC-173). 필드 이름은 DB 컬럼 그대로이고 프론트(ROC-43) 목데이터와 같다.
 *
 * <p>
 * 대분류의 {@code parentCategoryId}는 {@code null}로 준다(키를 빼지 않는다). {@code naverCategoryCode}는 V11부터 모든 행에 있고 겹치지
 * 않는다(ROC-227, ADR-032).
 * {@code name}은 저장된 값 그대로다. 표시용 이름은 ADR-032에서 정해지지 않았다.
 * {@code amountUnit}(g·ml)은 등록 화면이 전체 중량 입력란에 보일 단위다(ROC-180).
 */
public record CategoryItem(int id, Integer parentCategoryId, int depth, String name,
		@JsonProperty("isOpen") boolean isOpen, int sortOrder, String naverCategoryCode, String amountUnit) {

	public static CategoryItem from(Category category) {
		return new CategoryItem(category.getId(), category.getParentCategoryId(), category.getDepth(),
				category.getName(), category.isOpen(), category.getSortOrder(), category.getNaverCategoryCode(),
				category.getAmountUnit());
	}

}
