package com.naeilmarket.rocket.event;

import java.sql.PreparedStatement;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import tools.jackson.databind.JsonNode;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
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
 * <li>소비자 상태를 입력 검사보다 먼저 확인한다. 탈퇴했으면 403 {@code ACCOUNT_WITHDRAWN}, 행이 없으면 401 {@code UNAUTHORIZED}.</li>
 * <li>consumerId는 토큰에서, ageGroup·gender는 소비자 행에서, categoryId는 받은 시점의 상품에서 채운다. 클라이언트가 같은 이름의
 * 값을 보내도 읽지 않는다.</li>
 * <li>저장기({@link BehaviorEventRecorder})는 외래 키를 업무 오류로 바꾸지 않으므로 상품·가상 주문이 있는지와 가상 주문이 토큰
 * 소비자의 것인지를 저장 전에 확인한다. 없는 주문과 다른 소비자의 주문은 같은 {@code INVALID_EVENT}로 응답해 주문이 있는지
 * 드러내지 않는다. 주문 품목·수량이 이벤트와 맞는지는 보지 않는다(ROC-117).</li>
 * <li>상품·주문은 이벤트마다 읽지 않고 묶음 단위로 한 번에 읽는다.</li>
 * <li>소비자 확인·참조 확인·저장을 한 트랜잭션에서 한다. 저장기는 이 트랜잭션에 합류하고(REQUIRED), 격리 수준은 PostgreSQL
 * 기본값 READ COMMITTED를 그대로 쓴다. 거부하면 아무것도 저장되지 않는다.</li>
 * </ul>
 */
@Service
public class BehaviorEventService {

	private static final String OWN_ORDERS_SQL = """
			select id from "virtualOrder" where id = any(?) and "consumerId" = ?
			""";

	private final BehaviorEventRecorder recorder;

	private final ConsumerRepository consumers;

	private final ProductRepository products;

	private final JdbcTemplate jdbc;

	public BehaviorEventService(BehaviorEventRecorder recorder, ConsumerRepository consumers,
			ProductRepository products, JdbcTemplate jdbc) {
		this.recorder = recorder;
		this.consumers = consumers;
		this.products = products;
		this.jdbc = jdbc;
	}

	/**
	 * @param events 요청 본문의 {@code events} 값. 검사 전이라 없거나 배열이 아닐 수 있다.
	 */
	@Transactional
	public BehaviorEventRecordResult collect(AuthenticatedAccount account, JsonNode events) {
		UUID consumerId = Ownership.requireConsumer(account);
		Consumer consumer = activeConsumer(consumerId);
		List<ReceivedEvent> received = ReceivedEventParser.parseAll(events);
		Map<UUID, Integer> categoryByProduct = categoriesOf(received);
		Set<UUID> ownOrders = ordersOwnedBy(consumerId, received);
		rejectBrokenReferences(received, categoryByProduct, ownOrders);
		List<NewBehaviorEvent> toRecord = received.stream()
			.map((event) -> event.toNew(consumer, categoryByProduct.get(event.productId())))
			.toList();
		return this.recorder.record(toRecord);
	}

	/**
	 * 묶음이 가리키는 상품의 현재 세부 카테고리. 상품마다 따로 읽지 않고 한 번에 읽는다. 없는 상품은 담기지 않는다.
	 */
	private Map<UUID, Integer> categoriesOf(List<ReceivedEvent> received) {
		List<UUID> productIds = received.stream().map(ReceivedEvent::productId).distinct().toList();
		return this.products.findAllById(productIds)
			.stream()
			.collect(Collectors.toMap(Product::getId, Product::getCategoryId));
	}

	/**
	 * 묶음의 가상 구매가 가리키는 주문 중 토큰 소비자의 것. 없는 주문과 다른 소비자의 주문은 모두 빠진다.
	 * "virtualOrder" 엔티티는 가상 주문 작업(ROC-112)이 만들 예정이라 여기서는 SQL로 읽는다.
	 */
	private Set<UUID> ordersOwnedBy(UUID consumerId, List<ReceivedEvent> received) {
		List<UUID> orderIds = received.stream()
			.map(ReceivedEvent::virtualOrderId)
			.filter(Objects::nonNull)
			.distinct()
			.toList();
		if (orderIds.isEmpty()) {
			return Set.of();
		}
		// 묶음 건수에 상한이 없어 id 목록을 바인드 변수 하나(배열)로 넘긴다. in (?, ?, …)은 바인드 변수 한도(65,535개)에 걸릴 수 있다.
		return new HashSet<>(this.jdbc.query((connection) -> {
			PreparedStatement ps = connection.prepareStatement(OWN_ORDERS_SQL);
			ps.setArray(1, connection.createArrayOf("uuid", orderIds.toArray()));
			ps.setObject(2, consumerId);
			return ps;
		}, (rs, rowNum) -> rs.getObject(1, UUID.class)));
	}

	/**
	 * 없는 상품, 없거나 다른 소비자의 가상 주문을 가리키는 이벤트를 요청 순서대로 모두 담아 거부한다. 숨김(hidden) 상품은 여기서 막지 않는다
	 * (진열 상태별 수집 규칙은 에픽 07-04).
	 */
	private static void rejectBrokenReferences(List<ReceivedEvent> received, Map<UUID, Integer> categoryByProduct,
			Set<UUID> ownOrders) {
		List<String> brokenIds = received.stream()
			.filter((event) -> !categoryByProduct.containsKey(event.productId())
					|| (event.virtualOrderId() != null && !ownOrders.contains(event.virtualOrderId())))
			.map((event) -> event.id().toString())
			.toList();
		if (!brokenIds.isEmpty()) {
			throw ReceivedEventParser.invalidEvent(brokenIds);
		}
	}

	/**
	 * accessToken은 만료까지 유효하므로(ADR-008) 탈퇴 뒤에도 남은 토큰으로 들어올 수 있다. 행이 없으면 토큰의 계정을 알 수 없어 401로 본다.
	 */
	private Consumer activeConsumer(UUID consumerId) {
		Consumer consumer = this.consumers.findById(consumerId)
			.orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
		if (consumer.isWithdrawn()) {
			throw new BusinessException(ErrorCode.ACCOUNT_WITHDRAWN);
		}
		return consumer;
	}

}
