package com.naeilmarket.rocket.category.service;

import java.util.List;

import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.category.dto.CategoryItem;
import com.naeilmarket.rocket.category.persistence.CategoryRepository;

/**
 * 카테고리 목록(API 명세서 §5, ROC-173, ADR 2026-11-03-category-list-api).
 *
 * <p>
 * 3단계 전체를 평평한 목록으로 준다. {@code isOpen = false}도 넣는다. "준비 중" 표시는 화면이 정한다(명세 §5).
 */
@Service
public class CategoryService {

	/**
	 * depth가 먼저라 부모가 항상 자식보다 앞에 온다. 같은 부모의 자식끼리는 sortOrder → id 순서이고, id는 sortOrder가 같을 때
	 * 순서를 고정한다.
	 */
	private static final Sort LIST_ORDER = Sort.by("depth", "sortOrder", "id");

	private final CategoryRepository categories;

	CategoryService(CategoryRepository categories) {
		this.categories = categories;
	}

	@Transactional(readOnly = true)
	public List<CategoryItem> list() {
		return this.categories.findAll(LIST_ORDER).stream().map(CategoryItem::from).toList();
	}

}
