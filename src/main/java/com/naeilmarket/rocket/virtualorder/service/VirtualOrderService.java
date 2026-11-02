package com.naeilmarket.rocket.virtualorder.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService.Outcome;
import com.naeilmarket.rocket.common.idempotency.IdempotentRequestType;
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
 * <li>{@code Idempotency-Key}는 필수다. 같은 소비자·같은 키·같은 본문의 재요청은 주문·이벤트를 새로 만들지 않고, 처음 201 본문을
 * 저장된 주문 스냅샷으로 다시 만들어 돌려준다(공통 ADR-012·ADR-028 결정 4, ROC-126). 다른 키로 같은 본문을 보내면 반복 구매로
 * 보고 새 주문을 만든다(AC-09, BR-007).</li>
 * </ul>
 *
 * <p>
 * 검사 순서(ADR 2026-11-02-virtual-order-idempotency): 역할 → 소비자 상태 → 헤더(400) → 같은 키 재생(다른 본문이면 409) →
 * {@code INVALID_INPUT} → {@code INVALID_QUANTITY} → {@code PRODUCT_NOT_LISTED}. 본문·상품 검사는
 * {@link IdempotencyService#execute} 안에서 한다. 그래서 상품을 내린 뒤에도 같은 키 재요청은 처음 응답을 재생하고, 업무 오류로
 * 실패하면 멱등 기록도 함께 롤백되어 같은 키로 고친 본문을 다시 보낼 수 있다.
 *
 * <p>
 * 주문은 상품 행을 명시적으로 잠그지 않는다. 진열 상태는 잠금 없는 SELECT로 읽고(READ COMMITTED), 상품 행에 걸리는 잠금은
 * 주문 항목·구매 이벤트 INSERT의 외래 키 검사가 잡는 FOR KEY SHARE뿐이다. 상품 내리기(ROC-131)의 FOR NO KEY UPDATE와 충돌하지
 * 않아 서로 막거나 교착하지 않는다. 그래서 내리기 응답 뒤에 커밋되는 주문·virtual_purchase가 생길 수 있고, 이를 허용한다(주문이
 * 읽은 시점의 진열 상태로 받은 것으로 본다. 이유는 위 ADR). 같은 키의 동시 요청은 {@link IdempotencyService}의 advisory lock이
 * 줄 세운다.
 */
@Service
public class VirtualOrderService {

	/** {@code PRODUCT_NOT_LISTED}의 {@code details} 키. 문제 상품 ID를 요청 순서대로 담는다. */
	static final String PRODUCT_IDS_DETAIL = "productIds";

	private final VirtualOrderStore store;

	private final VirtualOrderNumberGenerator orderNumbers;

	private final ConsumerRepository consumers;

	private final BehaviorEventRecorder eventRecorder;

	private final IdempotencyService idempotency;

	VirtualOrderService(VirtualOrderStore store, VirtualOrderNumberGenerator orderNumbers,
			ConsumerRepository consumers, BehaviorEventRecorder eventRecorder, IdempotencyService idempotency) {
		this.store = store;
		this.orderNumbers = orderNumbers;
		this.consumers = consumers;
		this.eventRecorder = eventRecorder;
		this.idempotency = idempotency;
	}

	/**
	 * 주문을 저장하고 저장한 주문을 돌려준다. 같은 키의 재요청이면 처음 저장한 주문을 돌려준다.
	 * @param account 토큰의 계정. 주문자는 항상 이 계정이다
	 * @param request 요청 본문
	 * @param idempotencyKeyHeader {@link IdempotencyService#header}. 소비자 상태 확인 뒤에 읽는다
	 * @throws BusinessException 소비자가 아니면 {@code FORBIDDEN}(경로 규칙을 거치면 그 전에 {@code CONSUMER_ONLY}),
	 * 소비자 계정이 없으면 {@code UNAUTHORIZED}, 탈퇴한 소비자면 {@code ACCOUNT_WITHDRAWN}, 헤더가 없거나 비었거나 255바이트를
	 * 넘으면 {@code INVALID_INPUT}(fields {@code Idempotency-Key}), 같은 키로 다른 본문이면 {@code CONFLICT}, 본문 형식
	 * 오류면 {@code INVALID_INPUT}, 수량이 1~99 밖이면 {@code INVALID_QUANTITY}, 없거나 진열 중이 아닌 상품이 있으면
	 * {@code PRODUCT_NOT_LISTED}(details {@code productIds})
	 */
	@Transactional
	public VirtualOrderResponse place(AuthenticatedAccount account, VirtualOrderRequest request,
			Supplier<String> idempotencyKeyHeader) {
		Consumer consumer = checkConsumer(account);
		String key = IdempotencyService.requireKey(idempotencyKeyHeader);
		String requestHash = VirtualOrderRequestHash.of(request);
		Outcome outcome = this.idempotency.execute(account, IdempotentRequestType.VIRTUAL_ORDER, key, requestHash,
				() -> createOrder(account, consumer, request));
		// 새로 만든 주문도 재생과 같이 저장한 행으로 응답을 만든다. 처음 응답과 재생 응답이 같은 경로라 어긋나지 않는다.
		VirtualOrderResponse saved = this.store.findOrder(outcome.resourceId(), consumer.getId())
			.orElseThrow(() -> new IllegalStateException("virtual order of idempotency record not found"));
		return inRequestOrder(saved, request);
	}

	/**
	 * 본문·상품을 검사하고 주문·항목·구매 이벤트를 저장한 뒤 주문 ID를 돌려준다. {@link IdempotencyService#execute}의 action이라
	 * 기존 행을 명시적으로 잠그지 않는다. 상품은 잠금 없이 읽는다. INSERT의 외래 키 검사가 참조 행(상품·소비자·카테고리)에
	 * FOR KEY SHARE를 잡지만, 이 잠금과 충돌하는 FOR UPDATE를 그 행에 거는 경로가 없어 같은 키 잠금과 교착하지 않는다.
	 * orderNo의 advisory lock은 행 잠금이 아니고 키가 주문 날짜라, 같은 키 잠금을 기다리는 요청과 서로 기다리지 않는다.
	 */
	private UUID createOrder(AuthenticatedAccount account, Consumer consumer, VirtualOrderRequest request) {
		List<OrderLine> lines = VirtualOrderRequestValidator.validate(request);

		Map<UUID, ListedProduct> products = this.store
			.findListedProducts(lines.stream().map(OrderLine::productId).toList())
			.stream()
			.collect(Collectors.toMap(ListedProduct::id, Function.identity()));
		requireAllListed(lines, products);

		List<OrderedItem> orderedItems = new ArrayList<>(lines.size());
		// 합계는 long으로 센다. 단가 최대(int 최대) × 수량 99 × 항목 50도 약 1.06e13이라 long에서 넘치지 않는다
		// (docs/adr/2026-10-30-virtual-order-limits.md). addExact·multiplyExact는 그 가정이 깨졌을 때를 위한 안전장치다.
		long totalAmount = 0;
		for (OrderLine line : lines) {
			ListedProduct product = products.get(line.productId());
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
		return orderId;
	}

	/**
	 * 없거나 진열 중이 아닌 상품을 요청 순서대로 모두 모아 한 번에 알린다. 없는 상품과 내린 상품은 구분하지 않고(명세 §8의
	 * 진열되지 않은 상품), 하나라도 있으면 주문 전체를 거부한다. ID는 소문자 uuid 문자열이다(요청에서 대문자로 보내도 같다).
	 */
	private static void requireAllListed(List<OrderLine> lines, Map<UUID, ListedProduct> products) {
		List<String> unlisted = lines.stream()
			.map(OrderLine::productId)
			.filter((productId) -> !products.containsKey(productId))
			.map(UUID::toString)
			.toList();
		if (!unlisted.isEmpty()) {
			throw new BusinessException(ErrorCode.PRODUCT_NOT_LISTED, ErrorCode.PRODUCT_NOT_LISTED.message(),
					Map.of(PRODUCT_IDS_DETAIL, unlisted));
		}
	}

	/**
	 * 저장한 항목을 요청의 항목 순서로 맞춘다. {@code virtualOrderItem}에는 순서 컬럼이 없지만 응답 항목은 요청 순서다. 같은 키의
	 * 재요청은 요청 해시가 같아 항목 순서도 같으므로 요청으로 순서를 되살린다. 여기 오는 요청은 검사를 통과한 주문의 본문이거나 그와
	 * 해시가 같은 본문이라, 항목의 productId는 모두 uuid 형식이다.
	 */
	private static VirtualOrderResponse inRequestOrder(VirtualOrderResponse saved, VirtualOrderRequest request) {
		List<UUID> requestOrder = request.items()
			.stream()
			.map((item) -> UUID.fromString(item.productId()))
			.toList();
		List<VirtualOrderResponse.Item> items = saved.items()
			.stream()
			.sorted(Comparator.comparingInt((VirtualOrderResponse.Item item) -> requestOrder.indexOf(item.productId())))
			.toList();
		return new VirtualOrderResponse(saved.id(), saved.orderNo(), saved.purchasePath(), saved.totalAmount(),
				saved.payLabel(), items, saved.createdAt());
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
