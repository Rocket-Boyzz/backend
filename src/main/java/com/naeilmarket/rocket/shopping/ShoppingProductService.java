package com.naeilmarket.rocket.shopping;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 장보기 상품 목록·상세(API 명세서 §8). 소비자·운영자 모두 같은 결과를 받는다.
 *
 * <p>
 * 노출 조건은 {@code product.status = 'listed'} 하나다. 카테고리의 {@code isOpen}과 기업 정지 여부는 보지 않는다.
 */
@Service
public class ShoppingProductService {

	private final ShoppingProductQuery query;

	ShoppingProductService(ShoppingProductQuery query) {
		this.query = query;
	}

	/**
	 * @param categoryId 이 카테고리와 정확히 같은 상품만. 비어 있으면 전체
	 * @param keyword keywords 원소 중 하나라도 이 값을 포함하는 상품만(대소문자 무시). 앞뒤 공백을 지우고, 비면 전체
	 */
	@Transactional(readOnly = true)
	public List<ShoppingProductItem> list(Integer categoryId, String keyword) {
		String keywordFilter = (keyword == null || keyword.isBlank()) ? null : keyword.strip();
		return this.query.findListed(categoryId, keywordFilter);
	}

}
