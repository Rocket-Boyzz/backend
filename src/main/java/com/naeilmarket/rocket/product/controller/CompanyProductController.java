package com.naeilmarket.rocket.product.controller;

import java.util.UUID;

import tools.jackson.databind.JsonNode;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.product.dto.CompanyProductListResponse;
import com.naeilmarket.rocket.product.dto.CompanyProductResponse;
import com.naeilmarket.rocket.product.service.CompanyProductListService;
import com.naeilmarket.rocket.product.service.CompanyProductListService.CompanyProductPage;
import com.naeilmarket.rocket.product.service.CompanyProductService;
import com.naeilmarket.rocket.product.service.CompanyProductService.HiddenProduct;

/**
 * 자사 상품 관리 API(API 명세서 §7). 기업만 부른다(경로 규칙 {@code /company/**}). 상품 내리기(ROC-131)와 자사 상품
 * 목록({@code GET /company/products}, ROC-194)이 있다.
 */
@RestController
@RequestMapping("/api/v1/company/products")
public class CompanyProductController {

	private final CompanyProductService service;

	private final CompanyProductListService listService;

	public CompanyProductController(CompanyProductService service, CompanyProductListService listService) {
		this.service = service;
		this.listService = listService;
	}

	// 숫자 파라미터도 문자열로 받는다. 형식 오류를 서비스가 항목별로 모아 details.fields로 알려 준다. 기업은 토큰으로만 정한다.
	@GetMapping
	public CompanyProductListResponse list(@RequestParam(required = false) String cursor,
			@RequestParam(required = false) String size, @AuthenticationPrincipal AuthenticatedAccount account) {
		CompanyProductPage page = this.listService.list(account, cursor, size);
		return new CompanyProductListResponse(page.items(), page.nextCursor());
	}

	// 본문은 JSON 값 그대로 받아 서비스가 소유 확인 뒤에 검사한다. DTO로 받으면 status 타입이 틀린 본문이 Jackson에서 먼저 실패해
	// 404·403보다 400 INVALID_INPUT이 앞선다. 본문이 없으면 status가 없는 것으로 보고 INVALID_STATUS, JSON이 아니면 공통 INVALID_INPUT이다.
	@PatchMapping("/{productId}")
	public CompanyProductResponse hide(@PathVariable UUID productId, @RequestBody(required = false) JsonNode body,
			@AuthenticationPrincipal AuthenticatedAccount account) {
		HiddenProduct hidden = this.service.hide(account, productId, body);
		return CompanyProductResponse.from(hidden.product(), hidden.productDraftId());
	}

}
