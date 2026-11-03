package com.naeilmarket.rocket.category.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.category.dto.CategoryListResponse;
import com.naeilmarket.rocket.category.dto.CategoryPriceStatsResponse;
import com.naeilmarket.rocket.category.service.CategoryPriceStatService;
import com.naeilmarket.rocket.category.service.CategoryService;

/**
 * 카테고리 목록 API(API 명세서 §5 #9, ROC-173)와 가격 참고 통계 API(#10, ROC-123). 역할 확인은 경로 규칙이 맡는다. 목록
 * ({@code RoleAccessRules.CATEGORY_LIST_PATH})은 로그인한 모든 역할, 가격 참고 통계({@code RoleAccessRules.COMPANY_PATHS})는
 * 기업만이고, 비회원은 401이다.
 */
@RestController
@RequestMapping("/api/v1/categories")
public class CategoryController {

	private final CategoryService service;

	private final CategoryPriceStatService priceStats;

	CategoryController(CategoryService service, CategoryPriceStatService priceStats) {
		this.service = service;
		this.priceStats = priceStats;
	}

	@GetMapping
	public CategoryListResponse list() {
		return new CategoryListResponse(this.service.list());
	}

	/**
	 * 세부 카테고리의 100g(ml)당 가격 참고 통계. {@code categoryId}는 문자열로 받아 서비스가 10진 정수인지 검사한다.
	 */
	@GetMapping("/{categoryId}/price-stats")
	public CategoryPriceStatsResponse priceStats(@PathVariable String categoryId) {
		return this.priceStats.get(categoryId);
	}

}
