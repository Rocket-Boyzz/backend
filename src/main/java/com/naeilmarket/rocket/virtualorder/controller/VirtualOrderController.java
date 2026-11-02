package com.naeilmarket.rocket.virtualorder.controller;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.virtualorder.dto.VirtualOrderRequest;
import com.naeilmarket.rocket.virtualorder.dto.VirtualOrderResponse;
import com.naeilmarket.rocket.virtualorder.service.VirtualOrderService;

/**
 * 가상 주문 API(API 명세서 §8). 실결제 없이 주문을 저장한다(BR-001). 소비자만 부를 수 있다.
 *
 * <p>
 * {@code Idempotency-Key} 헤더는 필수다(ROC-126, ADR 2026-11-02-virtual-order-idempotency). 여기서 읽지 않고 서비스가
 * 소비자 상태 확인 뒤에 읽는다. {@code @RequestHeader}로 받으면 헤더 오류가 소비자 상태(403)보다 먼저 나가고, 방화벽이
 * 거부한 값은 500이 된다. 같은 키의 재요청도 처음과 같은 201과 같은 본문이다.
 */
@RestController
@RequestMapping("/api/v1/virtual-orders")
public class VirtualOrderController {

	private final VirtualOrderService service;

	VirtualOrderController(VirtualOrderService service) {
		this.service = service;
	}

	@PostMapping
	public ResponseEntity<VirtualOrderResponse> place(@AuthenticationPrincipal AuthenticatedAccount account,
			@RequestBody VirtualOrderRequest request, HttpServletRequest httpRequest) {
		return ResponseEntity.status(HttpStatus.CREATED)
			.body(this.service.place(account, request, IdempotencyService.header(httpRequest)));
	}

}
