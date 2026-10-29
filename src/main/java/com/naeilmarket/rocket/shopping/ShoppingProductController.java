package com.naeilmarket.rocket.shopping;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.shopping.ShoppingProductService.ShoppingProductPage;

/**
 * 장보기 상품 목록·상세 API(API 명세서 §8).
 */
@RestController
@RequestMapping("/api/v1/products")
public class ShoppingProductController {

	private final ShoppingProductService service;

	ShoppingProductController(ShoppingProductService service) {
		this.service = service;
	}

	@GetMapping
	public ProductListResponse list(@RequestParam(required = false) Integer categoryId,
			@RequestParam(required = false) String keyword, @RequestParam(required = false) String cursor,
			@RequestParam(required = false) Integer size) {
		ShoppingProductPage page = this.service.list(categoryId, keyword, cursor, size);
		return new ProductListResponse(page.items(), page.nextCursor());
	}

	public record ProductListResponse(List<ShoppingProductItem> items, String nextCursor) {
	}

}
