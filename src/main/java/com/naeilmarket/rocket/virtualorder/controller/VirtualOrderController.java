package com.naeilmarket.rocket.virtualorder.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.virtualorder.dto.VirtualOrderRequest;
import com.naeilmarket.rocket.virtualorder.dto.VirtualOrderResponse;
import com.naeilmarket.rocket.virtualorder.service.VirtualOrderService;

/**
 * 가상 주문 API(API 명세서 §8). 실결제 없이 주문을 저장한다(BR-001). 소비자만 부를 수 있다.
 *
 * <p>
 * Idempotency-Key 중복 방지는 ROC-126에서 붙인다. 지금은 헤더가 와도 읽지 않는다.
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
			@RequestBody VirtualOrderRequest request) {
		return ResponseEntity.status(HttpStatus.CREATED).body(this.service.place(account, request));
	}

}
