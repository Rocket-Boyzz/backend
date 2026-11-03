package com.naeilmarket.rocket.category.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.category.dto.CategoryListResponse;
import com.naeilmarket.rocket.category.service.CategoryService;

/**
 * 카테고리 목록 API(API 명세서 §5 #9, ROC-173). 로그인한 모든 역할이 부른다. 역할 확인은 경로 규칙
 * ({@code RoleAccessRules.CATEGORY_LIST_PATH})이 맡고, 비회원은 401이다.
 */
@RestController
@RequestMapping("/api/v1/categories")
public class CategoryController {

	private final CategoryService service;

	CategoryController(CategoryService service) {
		this.service = service;
	}

	@GetMapping
	public CategoryListResponse list() {
		return new CategoryListResponse(this.service.list());
	}

}
