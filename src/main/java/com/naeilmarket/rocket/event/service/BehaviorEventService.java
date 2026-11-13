package com.naeilmarket.rocket.event.service;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.consumer.entity.Consumer;
import com.naeilmarket.rocket.consumer.persistence.ConsumerRepository;
import com.naeilmarket.rocket.event.entity.NewBehaviorEvent;
import com.naeilmarket.rocket.event.persistence.BehaviorEventRecordResult;
import com.naeilmarket.rocket.event.persistence.BehaviorEventRecorder;

/**
 * 행동 이벤트 수집(API 명세서 §9, FR-030, ADR-015). 받은 묶음을 검사하고 서버 값을 채워 {@link BehaviorEventRecorder}로
 * 저장한다. impression·product_view·cart_add만 받는다. 가상 구매 이벤트는 가상 주문 API가 주문 저장과 같은 트랜잭션에서
 * 기록한다(ADR-028).
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>소비자 상태를 입력 검사보다 먼저 확인한다. 탈퇴했으면 403 {@code ACCOUNT_WITHDRAWN}, 행이 없으면 401 {@code UNAUTHORIZED}.</li>
 * <li>consumerId는 토큰에서, ageGroup·gender는 소비자 행에서, categoryId는 받은 시점의 상품에서 채운다. 클라이언트가 같은 이름의
 * 값을 보내도 읽지 않는다.</li>
 * <li>이미 저장된 id는 상품 확인보다 먼저 가려 낸다. 내용을 비교하지 않고 저장하지 않으며 {@code duplicates}에 담는다(공통 ADR-026
 * 결정 1). 상품을 내린 뒤 재전송해도 400이 아니라 중복이다. 이 이벤트는 카테고리를 채울 수 없을 수 있어 저장기에 넘기지 않는다
 * (ADR 2026-11-03-event-duplicate-before-product-check).</li>
 * <li>저장기({@link BehaviorEventRecorder})는 외래 키를 업무 오류로 바꾸지 않으므로 상품이 있는지를 저장 전에 확인한다. 상품은
 * 이벤트마다 읽지 않고 묶음 단위로 한 번에 읽는다.</li>
 * <li>진열 중({@code status = 'listed'})인 상품만 받는다. 새 id의 이벤트가 내린(hidden) 상품을 가리키면 없는 상품과 같이 400
 * {@code INVALID_EVENT}로 거부해 내린 뒤의 행동을 수집하지 않는다(FR-048, ROC-131). 내리기 전에 저장된 이벤트는 그대로 둔다. 상품 행을
 * 잠그지 않으므로 내리기와 같은 순간에 커밋된 묶음은 받아질 수 있다(가상 주문의 상품 확인과 같음, ADR 2026-11-02-product-hide).</li>
 * <li>소비자 확인·참조 확인·저장을 한 트랜잭션에서 한다. 저장기는 이 트랜잭션에 합류하고(REQUIRED), 격리 수준은 PostgreSQL
 * 기본값 READ COMMITTED를 그대로 쓴다. 거부하면 아무것도 저장되지 않는다.</li>
 * </ul>
 */
@Service
public class BehaviorEventService {

	private static final String PRODUCT_CATEGORIES_SQL = """
			select id, "categoryId" from product where id = any(?) and status = 'listed'
			""";

	private static final String STORED_EVENT_IDS_SQL = """
			select id from "behaviorEvent" where id = any(?)
			""";

	private final BehaviorEventRecorder recorder;

	private final ConsumerRepository consumers;

	private final JdbcTemplate jdbc;

	public BehaviorEventService(BehaviorEventRecorder recorder, ConsumerRepository consumers, JdbcTemplate jdbc) {
		this.recorder = recorder;
		this.consumers = consumers;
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
		Set<UUID> storedIds = storedIdsOf(received);
		List<ReceivedEvent> fresh = received.stream().filter((event) -> !storedIds.contains(event.id())).toList();
		Map<UUID, Integer> categoryByProduct = categoriesOf(fresh);
		rejectUnlistedProducts(fresh, categoryByProduct);
		List<NewBehaviorEvent> toRecord = fresh.stream()
			.map((event) -> event.toNew(consumer, categoryByProduct.get(event.productId())))
			.toList();
		return withStoredDuplicates(received, storedIds, this.recorder.record(toRecord));
	}

	/**
	 * 묶음의 이벤트 id 중 이미 저장된 id. 같은 트랜잭션(READ COMMITTED)에서 읽으므로 아직 커밋되지 않은 다른 요청의 id는 담기지 않고,
	 * 그 id는 새 id로 상품을 확인한 뒤 저장기의 중복 처리(커밋을 기다렸다가 건너뜀)를 따른다. id 목록은 {@link #categoriesOf}와 같은
	 * 이유로 배열 바인드 변수 하나로 넘긴다.
	 */
	private Set<UUID> storedIdsOf(List<ReceivedEvent> received) {
		Object[] eventIds = received.stream().map(ReceivedEvent::id).distinct().toArray();
		Set<UUID> stored = new HashSet<>();
		this.jdbc.query((connection) -> {
			PreparedStatement ps = connection.prepareStatement(STORED_EVENT_IDS_SQL);
			ps.setArray(1, connection.createArrayOf("uuid", eventIds));
			return ps;
		}, (ResultSet rs) -> {
			stored.add(rs.getObject("id", UUID.class));
		});
		return stored;
	}

	/**
	 * 저장기 결과에 저장기로 넘기지 않은 이미 저장된 id를 더해 요청 순서로 다시 만든다. 저장기의 규칙과 같이 새로 저장된 id는 묶음에서
	 * 처음 나온 것만 saved이고, 나머지(반복, 이미 저장된 id, 동시 요청이 먼저 저장한 id)는 나온 횟수만큼 duplicates다.
	 */
	private static BehaviorEventRecordResult withStoredDuplicates(List<ReceivedEvent> received, Set<UUID> storedIds,
			BehaviorEventRecordResult recorded) {
		if (storedIds.isEmpty()) {
			return recorded;
		}
		Set<UUID> unclaimed = new HashSet<>(recorded.saved());
		List<UUID> saved = new ArrayList<>();
		List<UUID> duplicates = new ArrayList<>();
		for (ReceivedEvent event : received) {
			(unclaimed.remove(event.id()) ? saved : duplicates).add(event.id());
		}
		return new BehaviorEventRecordResult(saved, duplicates);
	}

	/**
	 * 묶음이 가리키는 진열 중 상품의 현재 세부 카테고리. 상품마다 따로 읽지 않고 한 번에 읽는다. 없거나 내린 상품은 담기지 않는다.
	 * 묶음 건수에 상한이 없으므로 id 목록을 배열 바인드 변수 하나({@code = any(?)})로 넘긴다. {@code in (?, ?, …)}
	 * ({@code findAllById})은 서로 다른 상품이 PostgreSQL 바인드 변수 한도(65,535개)를 넘으면 실패한다.
	 */
	private Map<UUID, Integer> categoriesOf(List<ReceivedEvent> received) {
		Object[] productIds = received.stream().map(ReceivedEvent::productId).distinct().toArray();
		Map<UUID, Integer> categoryByProduct = new HashMap<>();
		this.jdbc.query((connection) -> {
			PreparedStatement ps = connection.prepareStatement(PRODUCT_CATEGORIES_SQL);
			ps.setArray(1, connection.createArrayOf("uuid", productIds));
			return ps;
		}, (ResultSet rs) -> {
			categoryByProduct.put(rs.getObject("id", UUID.class), rs.getInt("categoryId"));
		});
		return categoryByProduct;
	}

	/**
	 * 없거나 내린(hidden) 상품을 가리키는 새 id의 이벤트를 요청 순서대로 모두 담아 거부한다. 둘을 구분하지 않는다(장보기 상세의
	 * {@code PRODUCT_NOT_FOUND}와 같음). 프론트는 {@code details.eventIds}의 이벤트만 버리고 나머지를 다시 보낸다.
	 */
	private static void rejectUnlistedProducts(List<ReceivedEvent> received, Map<UUID, Integer> categoryByProduct) {
		List<String> unlistedIds = received.stream()
			.filter((event) -> !categoryByProduct.containsKey(event.productId()))
			.map((event) -> event.id().toString())
			.toList();
		if (!unlistedIds.isEmpty()) {
			throw ReceivedEventParser.invalidEvent(unlistedIds);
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
