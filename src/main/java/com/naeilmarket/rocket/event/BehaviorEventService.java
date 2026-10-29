package com.naeilmarket.rocket.event;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import tools.jackson.databind.JsonNode;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.consumer.Consumer;
import com.naeilmarket.rocket.consumer.ConsumerRepository;
import com.naeilmarket.rocket.product.Product;
import com.naeilmarket.rocket.product.ProductRepository;

/**
 * 행동 이벤트 수집(API 명세서 §9, FR-030, ADR-015). 받은 묶음을 검사하고 서버 값을 채워 {@link BehaviorEventRecorder}로
 * 저장한다.
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>consumerId는 토큰에서, ageGroup·gender는 소비자 행에서, categoryId는 받은 시점의 상품에서 채운다. 클라이언트가 같은 이름의
 * 값을 보내도 읽지 않는다.</li>
 * </ul>
 */
@Service
public class BehaviorEventService {

	private final BehaviorEventRecorder recorder;

	private final ConsumerRepository consumers;

	private final ProductRepository products;

	public BehaviorEventService(BehaviorEventRecorder recorder, ConsumerRepository consumers,
			ProductRepository products) {
		this.recorder = recorder;
		this.consumers = consumers;
		this.products = products;
	}

	/**
	 * @param events 요청 본문의 {@code events} 값. 검사 전이라 없거나 배열이 아닐 수 있다.
	 */
	@Transactional
	public BehaviorEventRecordResult collect(AuthenticatedAccount account, JsonNode events) {
		UUID consumerId = Ownership.requireConsumer(account);
		Consumer consumer = this.consumers.findById(consumerId).orElseThrow();
		List<ReceivedEvent> received = ReceivedEvent.parseAll(events);
		Map<UUID, Product> productsById = this.products
			.findAllById(received.stream().map(ReceivedEvent::productId).distinct().toList())
			.stream()
			.collect(Collectors.toMap(Product::getId, Function.identity()));
		List<NewBehaviorEvent> toRecord = received.stream()
			.map((event) -> event.toNew(consumer, productsById.get(event.productId()).getCategoryId()))
			.toList();
		return this.recorder.record(toRecord);
	}

}
