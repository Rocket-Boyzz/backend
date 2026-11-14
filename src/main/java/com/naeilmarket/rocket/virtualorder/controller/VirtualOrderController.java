package com.naeilmarket.rocket.virtualorder.controller;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.virtualorder.dto.VirtualOrderListResponse;
import com.naeilmarket.rocket.virtualorder.dto.VirtualOrderRequest;
import com.naeilmarket.rocket.virtualorder.dto.VirtualOrderResponse;
import com.naeilmarket.rocket.virtualorder.dto.VirtualOrderSummaryResponse;
import com.naeilmarket.rocket.virtualorder.service.VirtualOrderService;
import com.naeilmarket.rocket.virtualorder.service.VirtualOrderService.VirtualOrderPage;

/**
 * 가상 주문 API(API 명세서 §8). 실결제 없이 주문을 저장하고(BR-001), 본인 주문을 조회한다(FR-049, NFR-006). 소비자만
 * 부를 수 있다.
 *
 * <p>
 * {@code Idempotency-Key} 헤더는 필수다(ROC-126, ADR 2026-11-02-virtual-order-idempotency). 여기서 읽지 않고 서비스가
 * 소비자 상태 확인 뒤에 읽는다. {@code @RequestHeader}로 받으면 헤더 오류가 소비자 상태(403)보다 먼저 나가고, 방화벽이
 * 거부한 값은 500이 된다. 같은 키의 재요청도 처음과 같은 201과 같은 본문이다.
 *
 * <p>
 * 본인 주문 목록·상세(ROC-128, ADR 2026-11-02-virtual-order-lookup)는 POST 응답과 같은 모양을 돌려준다. 경로의 주문 ID와
 * 쿼리 파라미터는 문자열로 받는다. 형식 오류(400)를 소비자 상태(403) 뒤에 알리고, 틀린 항목을 {@code details.fields}에 모으기
 * 위해서다.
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

	@GetMapping
	public VirtualOrderListResponse list(@AuthenticationPrincipal AuthenticatedAccount account,
			@RequestParam(required = false) String cursor, @RequestParam(required = false) String size) {
		VirtualOrderPage page = this.service.list(account, cursor, size);
		return new VirtualOrderListResponse(page.items(), page.nextCursor());
	}

	/**
	 * 본인 주문 누적 합계(ROC-338). 더 구체적인 리터럴 매핑이라 {@code /{virtualOrderId}}보다 우선한다(선언 순서와 무관). 그래서 주문 ID로 해석(400)되지 않는다.
	 */
	@GetMapping("/summary")
	public VirtualOrderSummaryResponse summary(@AuthenticationPrincipal AuthenticatedAccount account) {
		return this.service.summary(account);
	}

	@GetMapping("/{virtualOrderId}")
	public VirtualOrderResponse detail(@AuthenticationPrincipal AuthenticatedAccount account,
			@PathVariable String virtualOrderId) {
		return this.service.detail(account, virtualOrderId);
	}

}
