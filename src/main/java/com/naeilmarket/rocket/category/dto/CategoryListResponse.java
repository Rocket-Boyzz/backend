package com.naeilmarket.rocket.category.dto;

import java.util.List;

/**
 * 카테고리 목록 응답. 전체가 수십 개라 페이지네이션 없이 {@code items}만 준다(ADR 2026-11-03-category-list-api).
 */
public record CategoryListResponse(List<CategoryItem> items) {
}
