package com.naeilmarket.rocket.shopping;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.shopping.ShoppingProductQuery.ListedRow;

/**
 * 장보기 상품 목록·상세(API 명세서 §8). 소비자·운영자 모두 같은 결과를 받는다.
 *
 * <p>
 * 노출 조건은 {@code product.status = 'listed'} 하나다. 카테고리의 {@code isOpen}과 기업 정지 여부는 보지 않는다.
 */
@Service
public class ShoppingProductService {

	static final int DEFAULT_PAGE_SIZE = 20;

	private final ShoppingProductQuery query;

	ShoppingProductService(ShoppingProductQuery query) {
		this.query = query;
	}

	/**
	 * @param categoryId 이 카테고리와 정확히 같은 상품만. 비어 있으면 전체
	 * @param keyword keywords 원소 중 하나라도 이 값을 포함하는 상품만(대소문자 무시). 앞뒤 공백을 지우고, 비면 전체
	 * @param cursor 이전 응답의 nextCursor. 비어 있으면 처음부터
	 * @param size 비어 있으면 20
	 */
	@Transactional(readOnly = true)
	public ShoppingProductPage list(Integer categoryId, String keyword, String cursor, Integer size) {
		String keywordFilter = isBlank(keyword) ? null : keyword.strip();
		ShoppingProductCursor after = isBlank(cursor) ? null : ShoppingProductCursor.decode(cursor).orElseThrow();
		int pageSize = (size != null) ? size : DEFAULT_PAGE_SIZE;

		// 한 행 더 읽어 다음 페이지가 있는지 본다.
		List<ListedRow> rows = this.query.findListed(categoryId, keywordFilter, after, pageSize + 1);
		if (rows.size() <= pageSize) {
			return new ShoppingProductPage(rows.stream().map(ListedRow::item).toList(), null);
		}
		List<ListedRow> page = rows.subList(0, pageSize);
		return new ShoppingProductPage(page.stream().map(ListedRow::item).toList(),
				page.get(page.size() - 1).cursor().encode());
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

	public record ShoppingProductPage(List<ShoppingProductItem> items, String nextCursor) {
	}

}
