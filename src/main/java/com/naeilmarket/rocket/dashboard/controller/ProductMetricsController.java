package com.naeilmarket.rocket.dashboard.controller;

import java.util.UUID;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse;
import com.naeilmarket.rocket.dashboard.service.ProductMetricsService;

/**
 * 기업 대시보드 상품 지표 API(API 명세서 §10). 기업만 부른다(경로 규칙 {@code /company/**}). 자사 상품인지는 서비스가 토큰의 기업 ID와
 * {@code product.companyId}로 확인한다.
 */
@RestController
@RequestMapping("/api/v1/company/products")
public class ProductMetricsController {

	private final ProductMetricsService service;

	public ProductMetricsController(ProductMetricsService service) {
		this.service = service;
	}

	// 날짜·단위는 문자열로 받는다. LocalDate·enum으로 받으면 형식 오류가 Spring 변환에서 먼저 나 404·403보다 앞서고 INVALID_RANGE로 알릴
	// 수 없다. 서비스가 소유 확인 뒤에 검사한다.
	@GetMapping("/{productId}/metrics")
	public ProductMetricsResponse metrics(@PathVariable UUID productId, @RequestParam(required = false) String from,
			@RequestParam(required = false) String to, @RequestParam(required = false) String unit,
			@AuthenticationPrincipal AuthenticatedAccount account) {
		return this.service.metrics(account, productId, from, to, unit);
	}

}
