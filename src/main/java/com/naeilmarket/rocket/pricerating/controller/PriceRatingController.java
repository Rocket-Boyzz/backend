package com.naeilmarket.rocket.pricerating.controller;

import tools.jackson.databind.JsonNode;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.pricerating.dto.PriceRatingResponse;
import com.naeilmarket.rocket.pricerating.service.PriceRatingService;

/**
 * 가상 주문 품목의 가격 평가 저장 API(ROC-314, docs/adr/2026-11-12-price-rating.md, FR-028·SCR-012). 소비자만 부른다(경로 규칙
 * {@code /virtual-orders/**}, 기업·운영자는 403 {@code CONSUMER_ONLY}). {@code Idempotency-Key}는 받지 않는다.
 *
 * <p>
 * 경로의 주문 ID와 본문은 문자열·JSON 값 그대로 받아 서비스가 검사한다. 타입으로 받으면 형식 오류가 소비자 상태(403)보다 먼저 나가고
 * 틀린 항목을 {@code details.fields}에 모아 알릴 수 없다. 본문이 없으면 필수 항목이 모두 빠진 것으로 본다(400
 * {@code INVALID_INPUT}). 본문이 JSON이 아니면 공통 {@code INVALID_INPUT}이다(월드컵 우승 결과 저장과 같다).
 */
@RestController
@RequestMapping("/api/v1/virtual-orders")
public class PriceRatingController {

	private final PriceRatingService service;

	PriceRatingController(PriceRatingService service) {
		this.service = service;
	}

	@PostMapping("/{virtualOrderId}/price-ratings")
	public ResponseEntity<PriceRatingResponse> submit(@AuthenticationPrincipal AuthenticatedAccount account,
			@PathVariable String virtualOrderId, @RequestBody(required = false) JsonNode body) {
		return ResponseEntity.status(HttpStatus.CREATED).body(this.service.submit(account, virtualOrderId, body));
	}

}
