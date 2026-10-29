package com.naeilmarket.rocket.virtualorder;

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

import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.virtualorder.VirtualOrderStore.ListedProduct;

/**
 * 가상 주문 저장(API 명세서 §8). 실제 결제나 외부 호출은 하지 않는다(BR-001).
 *
 * <ul>
 * <li>가격·합계는 지금 진열 중인 상품 가격으로 서버가 계산한다. 클라이언트가 보낸 가격은 받지 않는다.</li>
 * <li>주문 1행과 항목마다 1행(주문 당시 상품명·가격 스냅샷)을 한 트랜잭션에서 넣는다.</li>
 * <li>구매 행동 이벤트(virtual_purchase)는 여기서 만들지 않는다. 브라우저가 응답의 {@code id}를 담아
 * POST /events로 따로 보낸다.</li>
 * </ul>
 */
@Service
public class VirtualOrderService {

	private final VirtualOrderStore store;

	private final VirtualOrderNumberGenerator orderNumbers;

	VirtualOrderService(VirtualOrderStore store, VirtualOrderNumberGenerator orderNumbers) {
		this.store = store;
		this.orderNumbers = orderNumbers;
	}

	/**
	 * 주문을 저장하고 저장한 주문을 돌려준다.
	 * @param account 토큰의 계정. 주문자는 항상 이 계정이다
	 * @param request 요청 본문
	 */
	@Transactional
	public VirtualOrderResponse place(AuthenticatedAccount account, VirtualOrderRequest request) {
		List<OrderLine> lines = request.items()
			.stream()
			.map((item) -> new OrderLine(UUID.fromString(item.productId()), item.quantity().intValue()))
			.toList();

		Map<UUID, ListedProduct> products = this.store
			.findListedProducts(lines.stream().map(OrderLine::productId).toList())
			.stream()
			.collect(Collectors.toMap(ListedProduct::id, Function.identity()));

		List<VirtualOrderResponse.Item> items = new ArrayList<>(lines.size());
		int totalAmount = 0;
		for (OrderLine line : lines) {
			ListedProduct product = products.get(line.productId());
			items.add(new VirtualOrderResponse.Item(product.id(), product.name(), product.price(), line.quantity()));
			totalAmount = Math.addExact(totalAmount, Math.multiplyExact(product.price(), line.quantity()));
		}

		// DB(timestamptz)가 마이크로초까지 저장하므로 응답과 저장 값이 같도록 미리 자른다.
		Instant createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
		String orderNo = this.orderNumbers.next(createdAt);
		UUID orderId = this.store.insertOrder(orderNo, account.id(), request.purchasePath(), totalAmount,
				request.payLabel(), createdAt);
		this.store.insertItems(orderId, items);
		return new VirtualOrderResponse(orderId, orderNo, request.purchasePath(), totalAmount, request.payLabel(),
				items, createdAt);
	}

	private record OrderLine(UUID productId, int quantity) {
	}

}
