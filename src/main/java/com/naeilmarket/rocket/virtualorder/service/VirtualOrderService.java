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
import com.naeilmarket.rocket.event.entity.BehaviorEventType;
import com.naeilmarket.rocket.event.entity.NewBehaviorEvent;
import com.naeilmarket.rocket.event.persistence.BehaviorEventRecordResult;
import com.naeilmarket.rocket.event.persistence.BehaviorEventRecorder;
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
 * <li>구매 행동 이벤트(virtual_purchase)는 주문을 저장하는 같은 트랜잭션에서 품목마다 1건씩
 * {@link BehaviorEventRecorder}로 기록한다(공통 ADR-028, ROC-117). 주문과 이벤트는 함께 저장되거나 함께 롤백된다.</li>
 * </ul>
 */
@Service
public class VirtualOrderService {

	private final VirtualOrderStore store;

	private final VirtualOrderNumberGenerator orderNumbers;

	private final ConsumerRepository consumers;

	private final BehaviorEventRecorder eventRecorder;

	VirtualOrderService(VirtualOrderStore store, VirtualOrderNumberGenerator orderNumbers,
			ConsumerRepository consumers, BehaviorEventRecorder eventRecorder) {
		this.store = store;
		this.orderNumbers = orderNumbers;
		this.consumers = consumers;
		this.eventRecorder = eventRecorder;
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
		Consumer consumer = checkConsumer(account);
		List<OrderLine> lines = VirtualOrderRequestValidator.validate(request);

		Map<UUID, ListedProduct> products = this.store
			.findListedProducts(lines.stream().map(OrderLine::productId).toList())
			.stream()
			.collect(Collectors.toMap(ListedProduct::id, Function.identity()));

		List<OrderedItem> orderedItems = new ArrayList<>(lines.size());
		// 합계는 long으로 센다. 단가 최대(int 최대) × 수량 99 × 항목 50도 약 1.06e13이라 long에서 넘치지 않는다
		// (docs/adr/2026-10-30-virtual-order-limits.md). addExact·multiplyExact는 그 가정이 깨졌을 때를 위한 안전장치다.
		long totalAmount = 0;
		for (OrderLine line : lines) {
			ListedProduct product = products.get(line.productId());
			// 없는 상품과 내린 상품을 구분하지 않는다. 하나라도 있으면 주문 전체를 거부한다.
			if (product == null) {
				throw new BusinessException(ErrorCode.PRODUCT_NOT_LISTED);
			}
			orderedItems.add(new OrderedItem(
					new VirtualOrderResponse.Item(product.id(), product.name(), product.price(), line.quantity()),
					product.categoryId()));
			totalAmount = Math.addExact(totalAmount, Math.multiplyExact((long) product.price(), line.quantity()));
		}
		List<VirtualOrderResponse.Item> items = orderedItems.stream().map(OrderedItem::item).toList();

		// DB(timestamptz)가 마이크로초까지 저장하므로 응답과 저장 값이 같도록 미리 자른다.
		// 시각을 orderNo 잠금 전에 정하므로 동시 주문에서는 orderNo 순서와 createdAt 순서가 뒤집힐 수 있다. 의도한 차이다
		// (docs/adr/2026-10-29-virtual-order-api.md). 같은 시각에서 orderNo 날짜를 정하므로 둘의 KST 날짜는 항상 같다.
		Instant createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
		String orderNo = this.orderNumbers.next(createdAt);
		UUID orderId = this.store.insertOrder(orderNo, account.id(), request.purchasePath(), totalAmount,
				request.payLabel(), createdAt);
		this.store.insertItems(orderId, items);
		recordPurchaseEvents(consumer, orderId, createdAt, orderedItems);
		return new VirtualOrderResponse(orderId, orderNo, request.purchasePath(), totalAmount, request.payLabel(),
				items, createdAt);
	}

	/**
	 * 주문할 수 있는 소비자인지 확인한다. accessToken은 탈퇴 뒤에도 만료까지 유효하므로(ADR-008) 주문 트랜잭션에서
	 * 계정 상태를 다시 본다. 계정이 없으면 토큰 갱신(TokenRefreshService)과 같이 401로 둔다.
	 */
	private Consumer checkConsumer(AuthenticatedAccount account) {
		// 기업·운영자는 경로 규칙(RoleAccessRules)이 먼저 403 CONSUMER_ONLY로 막는다. 여기는 규칙이 빠졌을 때를 대비한
		// 이중 확인이다(공통 FORBIDDEN).
		UUID consumerId = Ownership.requireConsumer(account);
		Consumer consumer = this.consumers.findById(consumerId)
			.orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
		if (consumer.isWithdrawn()) {
			throw new BusinessException(ErrorCode.ACCOUNT_WITHDRAWN);
		}
		return consumer;
	}

	/**
	 * 주문 항목마다 virtual_purchase 이벤트 1건을 기록한다(공통 ADR-028 결정 1·3). 값 출처:
	 * <ul>
	 * <li>id: 서버가 만든 UUID</li>
	 * <li>productId·presentedPrice·quantity: 그 주문 항목, categoryId: 주문 시점 상품의 세부 카테고리</li>
	 * <li>virtualOrderId: 이 주문, occurredAt·receivedAt: 주문 createdAt(receivedAt은
	 * {@link BehaviorEventRecorder#record(List, Instant)}로 지정한다)</li>
	 * <li>consumerId·ageGroup·gender: 토큰의 계정과 그 프로필</li>
	 * </ul>
	 * 저장기의 부르는 쪽 조건은 이 트랜잭션이 지킨다. 격리 수준은 기본값 READ COMMITTED이고 저장기는 이 트랜잭션에 합류한다.
	 * 외래 키(소비자·진열 상품·상품의 카테고리·방금 넣은 주문)와 CHECK(가격 &gt; 0, 수량 1~99)는 위에서 이미 확인했고,
	 * 주문은 이 소비자로 방금 넣었으므로 소유도 맞다.
	 *
	 * <p>
	 * 서버가 새로 만든 UUID라 duplicates가 나올 일은 없다. 그래도 나오면 그 품목의 구매 이벤트가 없는 주문이 되어 구매 기록과
	 * 이벤트가 어긋나므로, 건너뛰지 않고 서버 오류(500)로 주문 전체를 롤백한다. 클라이언트는 다시 주문하면 된다.
	 */
	private void recordPurchaseEvents(Consumer consumer, UUID orderId, Instant createdAt,
			List<OrderedItem> orderedItems) {
		List<NewBehaviorEvent> events = new ArrayList<>(orderedItems.size());
		for (OrderedItem ordered : orderedItems) {
			VirtualOrderResponse.Item item = ordered.item();
			events.add(new NewBehaviorEvent(UUID.randomUUID(), BehaviorEventType.VIRTUAL_PURCHASE, consumer.getId(),
					item.productId(), ordered.categoryId(), consumer.getAgeGroup(), consumer.getGender(),
					item.presentedPrice(), item.quantity(), orderId, createdAt));
		}
		BehaviorEventRecordResult result = this.eventRecorder.record(events, createdAt);
		if (!result.duplicates().isEmpty()) {
			throw new IllegalStateException("virtual_purchase event id already exists");
		}
	}

	/**
	 * 주문 항목(응답·저장용 스냅샷)과 구매 이벤트에 쓸 주문 시점 상품의 카테고리를 함께 둔다. 따로 둔 두 목록을 순서로 맞추지
	 * 않도록 한 값으로 묶는다.
	 */
	private record OrderedItem(VirtualOrderResponse.Item item, int categoryId) {
	}

}
