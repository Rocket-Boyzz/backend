package com.naeilmarket.rocket.virtualorder.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.consumer.entity.Consumer;
import com.naeilmarket.rocket.consumer.persistence.ConsumerRepository;
import com.naeilmarket.rocket.virtualorder.dto.VirtualOrderRequest;
import com.naeilmarket.rocket.virtualorder.dto.VirtualOrderResponse;
import com.naeilmarket.rocket.virtualorder.persistence.VirtualOrderNumberGenerator;
import com.naeilmarket.rocket.virtualorder.persistence.VirtualOrderStore;
import com.naeilmarket.rocket.virtualorder.persistence.VirtualOrderStore.ListedProduct;
import com.naeilmarket.rocket.virtualorder.service.VirtualOrderRequestValidator.OrderLine;

/**
 * 가상 주문 저장(API 명세서 §8). 실제 결제나 외부 호출은 하지 않는다(BR-001).
 *
 * <ul>
 * <li>가격·합계는 지금 진열 중인 상품 가격으로 서버가 계산한다. 클라이언트가 보낸 가격은 받지 않는다.</li>
 * <li>주문 1행과 항목마다 1행(주문 당시 상품명·가격 스냅샷)을 한 트랜잭션에서 넣는다.</li>
 * <li>구매 행동 이벤트(virtual_purchase)는 아직 만들지 않는다. 공통 ADR-028에 따라 ROC-117에서 주문을 저장하는
 * 같은 트랜잭션에서 품목마다 기록한다.</li>
 * </ul>
 */
@Service
public class VirtualOrderService {

	private final VirtualOrderStore store;

	private final VirtualOrderNumberGenerator orderNumbers;

	private final ConsumerRepository consumers;

	VirtualOrderService(VirtualOrderStore store, VirtualOrderNumberGenerator orderNumbers,
			ConsumerRepository consumers) {
		this.store = store;
		this.orderNumbers = orderNumbers;
		this.consumers = consumers;
	}

	/**
	 * 주문을 저장하고 저장한 주문을 돌려준다.
	 * @param account 토큰의 계정. 주문자는 항상 이 계정이다
	 * @param request 요청 본문
	 * @throws BusinessException 소비자가 아니면 {@code FORBIDDEN}(경로 규칙을 거치면 그 전에 {@code CONSUMER_ONLY}),
	 * 소비자 계정이 없으면 {@code UNAUTHORIZED}, 탈퇴한 소비자면 {@code ACCOUNT_WITHDRAWN}, 본문 형식 오류면
	 * {@code INVALID_INPUT}, 수량이 1~99 밖이면 {@code INVALID_QUANTITY}, 없거나 진열 중이 아닌 상품이 있으면
	 * {@code PRODUCT_NOT_LISTED}
	 */
	@Transactional
	public VirtualOrderResponse place(AuthenticatedAccount account, VirtualOrderRequest request) {
		checkConsumer(account);
		List<OrderLine> lines = VirtualOrderRequestValidator.validate(request);

		Map<UUID, ListedProduct> products = this.store
			.findListedProducts(lines.stream().map(OrderLine::productId).toList())
			.stream()
			.collect(Collectors.toMap(ListedProduct::id, Function.identity()));

		List<VirtualOrderResponse.Item> items = new ArrayList<>(lines.size());
		int totalAmount = 0;
		for (OrderLine line : lines) {
			ListedProduct product = products.get(line.productId());
			// 없는 상품과 내린 상품을 구분하지 않는다. 하나라도 있으면 주문 전체를 거부한다.
			if (product == null) {
				throw new BusinessException(ErrorCode.PRODUCT_NOT_LISTED);
			}
			items.add(new VirtualOrderResponse.Item(product.id(), product.name(), product.price(), line.quantity()));
			totalAmount = Math.addExact(totalAmount, Math.multiplyExact(product.price(), line.quantity()));
		}

		// DB(timestamptz)가 마이크로초까지 저장하므로 응답과 저장 값이 같도록 미리 자른다.
		// 시각을 orderNo 잠금 전에 정하므로 동시 주문에서는 orderNo 순서와 createdAt 순서가 뒤집힐 수 있다. 의도한 차이다
		// (docs/adr/2026-10-29-virtual-order-api.md). 같은 시각에서 orderNo 날짜를 정하므로 둘의 KST 날짜는 항상 같다.
		Instant createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
		String orderNo = this.orderNumbers.next(createdAt);
		UUID orderId = this.store.insertOrder(orderNo, account.id(), request.purchasePath(), totalAmount,
				request.payLabel(), createdAt);
		this.store.insertItems(orderId, items);
		return new VirtualOrderResponse(orderId, orderNo, request.purchasePath(), totalAmount, request.payLabel(),
				items, createdAt);
	}

	/**
	 * 주문할 수 있는 소비자인지 확인한다. accessToken은 탈퇴 뒤에도 만료까지 유효하므로(ADR-008) 주문 트랜잭션에서
	 * 계정 상태를 다시 본다. 계정이 없으면 토큰 갱신(TokenRefreshService)과 같이 401로 둔다.
	 */
	private void checkConsumer(AuthenticatedAccount account) {
		// 기업·운영자는 경로 규칙(RoleAccessRules)이 먼저 403 CONSUMER_ONLY로 막는다. 여기는 규칙이 빠졌을 때를 대비한
		// 이중 확인이다(공통 FORBIDDEN).
		UUID consumerId = Ownership.requireConsumer(account);
		Consumer consumer = this.consumers.findById(consumerId)
			.orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
		if (consumer.isWithdrawn()) {
			throw new BusinessException(ErrorCode.ACCOUNT_WITHDRAWN);
		}
	}

}
