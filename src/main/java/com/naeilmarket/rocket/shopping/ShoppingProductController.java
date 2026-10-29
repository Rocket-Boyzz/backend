package com.naeilmarket.rocket.shopping;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 장보기 상품 목록·상세 API(API 명세서 §8).
 */
@RestController
@RequestMapping("/api/v1/products")
public class ShoppingProductController {

	private final ShoppingProductQuery query;

	ShoppingProductController(ShoppingProductQuery query) {
		this.query = query;
	}

	@GetMapping
	public ProductListResponse list(@RequestParam(required = false) Integer categoryId) {
		return new ProductListResponse(this.query.findListed(categoryId), null);
	}

	public record ProductListResponse(List<ShoppingProductItem> items, String nextCursor) {
	}

}
