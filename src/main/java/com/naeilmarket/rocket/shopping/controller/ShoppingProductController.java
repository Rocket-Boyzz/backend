package com.naeilmarket.rocket.shopping.controller;

import java.util.List;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.shopping.dto.ShoppingProductDetail;
import com.naeilmarket.rocket.shopping.dto.ShoppingProductItem;
import com.naeilmarket.rocket.shopping.service.ShoppingProductService;
import com.naeilmarket.rocket.shopping.service.ShoppingProductService.ShoppingProductPage;

/**
 * 장보기 상품 목록·상세 API(API 명세서 §8). 소비자·운영자가 부르고 기업은 부를 수 없다.
 * 역할 확인은 경로 규칙(ROC-110)이 맡고, 지금은 인증(비회원 401)만 확인한다.
 */
@RestController
@RequestMapping("/api/v1/products")
public class ShoppingProductController {

	private final ShoppingProductService service;

	ShoppingProductController(ShoppingProductService service) {
		this.service = service;
	}

	// 숫자 파라미터도 문자열로 받는다. 형식 오류를 서비스가 항목별로 모아 details.fields로 알려 준다.
	@GetMapping
	public ProductListResponse list(@RequestParam(required = false) String categoryId,
			@RequestParam(required = false) String keyword, @RequestParam(required = false) String cursor,
			@RequestParam(required = false) String size) {
		ShoppingProductPage page = this.service.list(categoryId, keyword, cursor, size);
		return new ProductListResponse(page.items(), page.nextCursor());
	}

	@GetMapping("/{productId}")
	public ShoppingProductDetail detail(@PathVariable UUID productId) {
		return this.service.detail(productId);
	}

	public record ProductListResponse(List<ShoppingProductItem> items, String nextCursor) {
	}

}
