package com.naeilmarket.rocket.event.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.consumer.entity.AgeGroup;
import com.naeilmarket.rocket.consumer.entity.Gender;
import com.naeilmarket.rocket.event.entity.BehaviorEventType;
import com.naeilmarket.rocket.event.entity.NewBehaviorEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

/**
 * 행동 이벤트 저장과 이벤트 id 중복 판정을 PostgreSQL 17(Testcontainers)에 실제로 저장하며 확인한다.
 * "behaviorEvent"는 consumer·product·category·virtualOrder를 외래 키로 가리키므로 테스트마다 그 행을 새로 만든다.
 * 테스트끼리 같은 DB를 쓰므로 이벤트 id·닉네임·주문 번호는 매번 새로 만든다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class JdbcBehaviorEventRecorderTests {

	private static final Instant OCCURRED_AT = Instant.parse("2026-11-02T01:23:45.678Z");

	@Autowired
	private BehaviorEventRecorder recorder;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private PlatformTransactionManager transactionManager;

	private UUID consumerId;

	private int categoryId;

	private UUID productId;

	@BeforeEach
	void createReferencedRows() {
		this.consumerId = insertConsumer();
		this.categoryId = insertCategory();
		this.productId = insertProduct(this.categoryId);
	}

	@Test
	@DisplayName("새 id의 이벤트는 저장하고 saved에 요청 순서대로 담는다")
	void savesNewEvents() {
		NewBehaviorEvent view = event(BehaviorEventType.PRODUCT_VIEW).build();
		NewBehaviorEvent cartAdd = event(BehaviorEventType.CART_ADD).build();

		BehaviorEventRecordResult result = this.recorder.record(List.of(view, cartAdd));

		assertThat(result.saved()).containsExactly(view.id(), cartAdd.id());
		assertThat(result.duplicates()).isEmpty();
		Map<String, Object> row = row(view.id());
		assertThat(row).containsEntry("eventType", "product_view")
			.containsEntry("consumerId", this.consumerId)
			.containsEntry("productId", this.productId)
			.containsEntry("categoryId", this.categoryId)
			.containsEntry("ageGroup", "20대")
			.containsEntry("gender", "여")
			.containsEntry("presentedPrice", 15900)
			.containsEntry("quantity", null)
			.containsEntry("virtualOrderId", null);
		assertThat(occurredAt(view.id())).isEqualTo(OCCURRED_AT);
		assertThat(row.get("receivedAt")).isNotNull();
		assertThat(row(cartAdd.id())).containsEntry("eventType", "cart_add");
	}

	@Test
	@DisplayName("가상 구매 이벤트는 수량과 가상 주문 id를 함께 저장한다")
	void savesVirtualPurchase() {
		UUID orderId = insertVirtualOrder(this.consumerId);
		NewBehaviorEvent purchase = purchase(3, orderId).build();

		BehaviorEventRecordResult result = this.recorder.record(List.of(purchase));

		assertThat(result.saved()).containsExactly(purchase.id());
		assertThat(row(purchase.id())).containsEntry("eventType", "virtual_purchase")
			.containsEntry("quantity", 3)
			.containsEntry("virtualOrderId", orderId);
	}

	@Test
	@DisplayName("같은 id·같은 내용을 다시 보내면 저장하지 않고 duplicates에 담으며 기존 행은 그대로다")
	void skipsResentEventWithSameContent() {
		NewBehaviorEvent view = event(BehaviorEventType.PRODUCT_VIEW).build();
		this.recorder.record(List.of(view));
		Map<String, Object> before = row(view.id());

		BehaviorEventRecordResult result = this.recorder.record(List.of(view));

		assertThat(result.saved()).isEmpty();
		assertThat(result.duplicates()).containsExactly(view.id());
		assertThat(countRows(view.id())).isOne();
		assertThat(row(view.id())).isEqualTo(before);
	}

	@Test
	@DisplayName("새 이벤트와 재전송 이벤트가 섞이면 새 것만 저장하고 각각 요청 순서대로 나눠 담는다")
	void splitsMixedBatch() {
		NewBehaviorEvent first = event(BehaviorEventType.IMPRESSION).build();
		NewBehaviorEvent second = event(BehaviorEventType.IMPRESSION).build();
		this.recorder.record(List.of(first, second));
		NewBehaviorEvent newView = event(BehaviorEventType.PRODUCT_VIEW).build();
		NewBehaviorEvent newCartAdd = event(BehaviorEventType.CART_ADD).build();

		BehaviorEventRecordResult result = this.recorder.record(List.of(second, newView, first, newCartAdd));

		assertThat(result.saved()).containsExactly(newView.id(), newCartAdd.id());
		assertThat(result.duplicates()).containsExactly(second.id(), first.id());
		assertThat(countRows(newView.id())).isOne();
		assertThat(countRows(newCartAdd.id())).isOne();
	}

	@Test
	@DisplayName("서버가 채우는 연령대·성별·카테고리가 바뀌어도 duplicates이고 기존 행을 유지한다")
	void keepsStoredServerFilledValues() {
		NewBehaviorEvent original = event(BehaviorEventType.PRODUCT_VIEW).build();
		this.recorder.record(List.of(original));
		EventBuilder resent = event(BehaviorEventType.PRODUCT_VIEW).withId(original.id());
		resent.ageGroup = AgeGroup.THIRTIES;
		resent.gender = Gender.MALE;
		resent.categoryId = insertCategory();

		BehaviorEventRecordResult result = this.recorder.record(List.of(resent.build()));

		assertThat(result.duplicates()).containsExactly(original.id());
		assertThat(row(original.id())).containsEntry("ageGroup", "20대")
			.containsEntry("gender", "여")
			.containsEntry("categoryId", this.categoryId);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("contentChanges")
	@DisplayName("이미 저장된 id면 내용이 달라도 비교하지 않고 duplicates에 담으며 처음 값을 유지한다")
	void keepsFirstValuesWhenResentWithDifferentContent(String changedField, ContentChange change) {
		NewBehaviorEvent original = purchase(2, insertVirtualOrder(this.consumerId)).build();
		this.recorder.record(List.of(original));
		Map<String, Object> before = row(original.id());
		EventBuilder resent = purchase(2, original.virtualOrderId()).withId(original.id());
		change.apply(this, resent);
		NewBehaviorEvent newView = event(BehaviorEventType.PRODUCT_VIEW).build();

		BehaviorEventRecordResult result = this.recorder.record(List.of(newView, resent.build()));

		assertThat(result.saved()).containsExactly(newView.id());
		assertThat(result.duplicates()).containsExactly(original.id());
		assertThat(row(original.id())).isEqualTo(before);
		assertThat(countRows(original.id())).isOne();
	}

	static List<Arguments> contentChanges() {
		return List.of(
				change("eventType", (t, b) -> {
					b.eventType = BehaviorEventType.PRODUCT_VIEW;
					b.quantity = null;
					b.virtualOrderId = null;
				}), change("productId", (t, b) -> b.productId = t.insertProduct(t.categoryId)),
				change("presentedPrice", (t, b) -> b.presentedPrice = 16900),
				change("occurredAt", (t, b) -> b.occurredAt = OCCURRED_AT.plusMillis(1)),
				change("quantity", (t, b) -> b.quantity = 3),
				change("virtualOrderId", (t, b) -> b.virtualOrderId = t.insertVirtualOrder(t.consumerId)),
				change("consumerId", (t, b) -> b.consumerId = t.insertConsumer()));
	}

	private static Arguments change(String field, ContentChange change) {
		return Arguments.of(field, change);
	}

	@Test
	@DisplayName("발생 시각만 다른 이벤트를 다시 보내면 duplicates이고 발생 시각은 처음 보낸 값이다(TC-EVT-003)")
	void keepsFirstOccurredAtWhenOnlyOccurredAtDiffers() {
		NewBehaviorEvent original = event(BehaviorEventType.PRODUCT_VIEW).build();
		this.recorder.record(List.of(original));
		EventBuilder resent = event(BehaviorEventType.PRODUCT_VIEW).withId(original.id());
		resent.occurredAt = OCCURRED_AT.plusSeconds(30);

		BehaviorEventRecordResult result = this.recorder.record(List.of(resent.build()));

		assertThat(result.duplicates()).containsExactly(original.id());
		assertThat(occurredAt(original.id())).isEqualTo(OCCURRED_AT);
	}

	@Test
	@DisplayName("소비자 id가 다른 이벤트를 같은 id로 보내도 duplicates이고 처음 소비자 id를 유지한다")
	void keepsFirstConsumerWhenConsumerDiffers() {
		NewBehaviorEvent original = event(BehaviorEventType.PRODUCT_VIEW).build();
		this.recorder.record(List.of(original));
		EventBuilder resent = event(BehaviorEventType.PRODUCT_VIEW).withId(original.id());
		resent.consumerId = insertConsumer();

		BehaviorEventRecordResult result = this.recorder.record(List.of(resent.build()));

		assertThat(result.duplicates()).containsExactly(original.id());
		assertThat(row(original.id())).containsEntry("consumerId", this.consumerId);
	}

	@Test
	@DisplayName("occurredAt은 DB 정밀도인 마이크로초까지만 잘라 저장한다")
	void storesOccurredAtTruncatedToMicroseconds() {
		EventBuilder original = event(BehaviorEventType.PRODUCT_VIEW);
		original.occurredAt = Instant.parse("2026-11-02T01:23:45.123456789Z");
		NewBehaviorEvent saved = original.build();

		this.recorder.record(List.of(saved));

		assertThat(occurredAt(saved.id())).isEqualTo(Instant.parse("2026-11-02T01:23:45.123456Z"));
	}

	@Test
	@DisplayName("한 묶음 안에 같은 id가 두 번 있으면 첫 번째만 저장하고 두 번째는 duplicates다(TC-EVT-003)")
	void savesFirstOfIdRepeatedTwiceInBatch() {
		NewBehaviorEvent view = event(BehaviorEventType.PRODUCT_VIEW).build();

		BehaviorEventRecordResult result = this.recorder.record(List.of(view, view));

		assertThat(result.saved()).containsExactly(view.id());
		assertThat(result.duplicates()).containsExactly(view.id());
		assertThat(countRows(view.id())).isOne();
	}

	@Test
	@DisplayName("한 묶음 안에 같은 id가 세 번 있으면 반복된 횟수만큼 duplicates에 담고 첫 번째 값을 저장한다")
	void savesFirstOfIdRepeatedThreeTimesInBatch() {
		NewBehaviorEvent newView = event(BehaviorEventType.PRODUCT_VIEW).build();
		NewBehaviorEvent repeated = event(BehaviorEventType.IMPRESSION).build();
		NewBehaviorEvent tripled = event(BehaviorEventType.IMPRESSION).build();
		EventBuilder laterTripled = event(BehaviorEventType.IMPRESSION).withId(tripled.id());
		laterTripled.occurredAt = OCCURRED_AT.plusSeconds(60);
		laterTripled.presentedPrice = 100;

		BehaviorEventRecordResult result = this.recorder
			.record(List.of(tripled, newView, repeated, laterTripled.build(), repeated, tripled));

		assertThat(result.saved()).containsExactly(tripled.id(), newView.id(), repeated.id());
		assertThat(result.duplicates()).containsExactly(tripled.id(), repeated.id(), tripled.id());
		assertThat(countRows(tripled.id())).isOne();
		assertThat(countRows(repeated.id())).isOne();
		assertThat(occurredAt(tripled.id())).isEqualTo(OCCURRED_AT);
		assertThat(row(tripled.id())).containsEntry("presentedPrice", 15900);
	}

	@Test
	@DisplayName("묶음 안에서 반복된 id가 이미 저장되어 있으면 첫 번째도 duplicates다")
	void reportsEveryRepeatAsDuplicateWhenAlreadyStored() {
		NewBehaviorEvent view = event(BehaviorEventType.PRODUCT_VIEW).build();
		this.recorder.record(List.of(view));

		BehaviorEventRecordResult result = this.recorder.record(List.of(view, view));

		assertThat(result.saved()).isEmpty();
		assertThat(result.duplicates()).containsExactly(view.id(), view.id());
		assertThat(countRows(view.id())).isOne();
	}

	@Test
	@DisplayName("같은 id가 커밋 전 다른 트랜잭션에 있으면 기다렸다가, 커밋되면 duplicates로 분류한다")
	void waitsForConcurrentInsertAndReportsDuplicate() throws Exception {
		NewBehaviorEvent view = event(BehaviorEventType.PRODUCT_VIEW).build();

		BehaviorEventRecordResult second = raceAgainstOpenTransaction(view, view, true);

		assertThat(second.saved()).isEmpty();
		assertThat(second.duplicates()).containsExactly(view.id());
		assertThat(countRows(view.id())).isOne();
	}

	@Test
	@DisplayName("같은 id가 커밋 전 다른 트랜잭션에 있다가 롤백되면 기다린 쪽이 저장한다")
	void savesWhenConcurrentInsertRollsBack() throws Exception {
		NewBehaviorEvent view = event(BehaviorEventType.PRODUCT_VIEW).build();

		BehaviorEventRecordResult second = raceAgainstOpenTransaction(view, view, false);

		assertThat(second.saved()).containsExactly(view.id());
		assertThat(countRows(view.id())).isOne();
	}

	@Test
	@DisplayName("동시에 들어온 같은 id가 내용이 달라도 나중 쪽은 duplicates이고 먼저 커밋한 값을 유지한다")
	void keepsFirstCommittedValuesUnderConcurrentDifferentContent() throws Exception {
		NewBehaviorEvent first = event(BehaviorEventType.PRODUCT_VIEW).build();
		EventBuilder changed = event(BehaviorEventType.PRODUCT_VIEW).withId(first.id());
		changed.presentedPrice = 9900;

		BehaviorEventRecordResult second = raceAgainstOpenTransaction(first, changed.build(), true);

		assertThat(second.duplicates()).containsExactly(first.id());
		assertThat(row(first.id())).containsEntry("presentedPrice", 15900);
	}

	@Test
	@DisplayName("여러 요청이 같은 이벤트를 동시에 보내도 한 번만 저장되고 나머지는 duplicates다")
	void savesOnceUnderConcurrentResends() throws Exception {
		NewBehaviorEvent view = event(BehaviorEventType.PRODUCT_VIEW).build();
		int requests = 8;
		ExecutorService executor = Executors.newFixedThreadPool(requests);
		try {
			CountDownLatch start = new CountDownLatch(1);
			List<Future<BehaviorEventRecordResult>> futures = new ArrayList<>();
			for (int i = 0; i < requests; i++) {
				futures.add(executor.submit(() -> {
					start.await();
					return this.recorder.record(List.of(view));
				}));
			}
			start.countDown();

			int saved = 0;
			int duplicates = 0;
			for (Future<BehaviorEventRecordResult> future : futures) {
				BehaviorEventRecordResult result = future.get(30, TimeUnit.SECONDS);
				saved += result.saved().size();
				duplicates += result.duplicates().size();
			}
			assertThat(saved).isOne();
			assertThat(duplicates).isEqualTo(requests - 1);
			assertThat(countRows(view.id())).isOne();
		}
		finally {
			executor.shutdownNow();
		}
	}

	@Test
	@DisplayName("같은 id들을 서로 다른 순서로 담은 묶음이 동시에 들어와도 교착 없이 id마다 한 번만 저장한다")
	void savesOnceWithoutDeadlockForReversedBatches() throws Exception {
		// 교착은 두 묶음이 겹쳐 실행될 때만 생기므로 여러 번 겨룬다.
		for (int round = 0; round < 5; round++) {
			raceReversedBatches();
		}
	}

	private void raceReversedBatches() throws Exception {
		List<NewBehaviorEvent> events = new ArrayList<>();
		for (int i = 0; i < 50; i++) {
			events.add(event(BehaviorEventType.IMPRESSION).build());
		}
		List<NewBehaviorEvent> reversed = new ArrayList<>(events);
		Collections.reverse(reversed);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			CountDownLatch start = new CountDownLatch(1);
			Future<BehaviorEventRecordResult> forward = executor.submit(() -> {
				start.await();
				return this.recorder.record(events);
			});
			Future<BehaviorEventRecordResult> backward = executor.submit(() -> {
				start.await();
				return this.recorder.record(reversed);
			});
			start.countDown();

			BehaviorEventRecordResult a = forward.get(30, TimeUnit.SECONDS);
			BehaviorEventRecordResult b = backward.get(30, TimeUnit.SECONDS);
			assertThat(a.saved().size() + b.saved().size()).isEqualTo(events.size());
			assertThat(a.duplicates().size() + b.duplicates().size()).isEqualTo(events.size());
			for (NewBehaviorEvent event : events) {
				assertThat(countRows(event.id())).isOne();
			}
		}
		finally {
			executor.shutdownNow();
		}
	}

	/**
	 * 첫 이벤트를 넣은 트랜잭션을 열어 둔 채 다른 스레드에서 두 번째 이벤트를 보낸다. 두 번째 요청이 행 잠금을 기다리는 것을
	 * 확인한 뒤 첫 트랜잭션을 커밋하거나 롤백하고, 두 번째 요청의 결과를 돌려준다.
	 */
	private BehaviorEventRecordResult raceAgainstOpenTransaction(NewBehaviorEvent first, NewBehaviorEvent second,
			boolean commitFirst) throws Exception {
		TransactionTemplate transaction = new TransactionTemplate(this.transactionManager);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		CountDownLatch inserted = new CountDownLatch(1);
		CountDownLatch finish = new CountDownLatch(1);
		try {
			Future<?> holder = executor.submit(() -> transaction.executeWithoutResult((status) -> {
				this.recorder.record(List.of(first));
				inserted.countDown();
				await(finish);
				if (!commitFirst) {
					status.setRollbackOnly();
				}
			}));
			assertThat(inserted.await(10, TimeUnit.SECONDS)).isTrue();
			Future<BehaviorEventRecordResult> waiter = executor.submit(() -> this.recorder.record(List.of(second)));
			awaitBlockedInsert();
			finish.countDown();
			holder.get(10, TimeUnit.SECONDS);
			return waiter.get(10, TimeUnit.SECONDS);
		}
		finally {
			finish.countDown();
			executor.shutdownNow();
		}
	}

	private void awaitBlockedInsert() throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (System.nanoTime() < deadline) {
			Integer waiting = this.jdbc.queryForObject("""
					select count(*) from pg_stat_activity
					where wait_event_type = 'Lock' and query like 'insert into "behaviorEvent"%'
					""", Integer.class);
			if (waiting != null && waiting > 0) {
				return;
			}
			Thread.sleep(20);
		}
		throw new AssertionError("second insert did not wait for the open transaction");
	}

	private static void await(CountDownLatch latch) {
		try {
			if (!latch.await(10, TimeUnit.SECONDS)) {
				throw new AssertionError("timed out waiting for test step");
			}
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new AssertionError(ex);
		}
	}

	@Test
	@DisplayName("한 insert 문 한도(1000행)를 넘는 묶음도 모두 저장하고, 다시 보내면 모두 duplicates다")
	void savesBatchLargerThanOneInsertChunk() {
		List<NewBehaviorEvent> events = new ArrayList<>();
		for (int i = 0; i < 1001; i++) {
			events.add(event(BehaviorEventType.IMPRESSION).build());
		}
		List<UUID> requestOrder = events.stream().map(NewBehaviorEvent::id).toList();

		BehaviorEventRecordResult first = this.recorder.record(events);
		BehaviorEventRecordResult resent = this.recorder.record(events);

		assertThat(first.saved()).containsExactlyElementsOf(requestOrder);
		assertThat(first.duplicates()).isEmpty();
		assertThat(resent.saved()).isEmpty();
		assertThat(resent.duplicates()).containsExactlyElementsOf(requestOrder);
		Integer stored = this.jdbc.queryForObject("select count(*) from \"behaviorEvent\" where \"productId\" = ?",
				Integer.class, this.productId);
		assertThat(stored).isEqualTo(1001);
	}

	// ===== 수신 시각 =====

	@Test
	@DisplayName("record(events)는 receivedAt을 DB 기본값 now()(트랜잭션 시작 시각)로 둔다")
	void leavesReceivedAtToDatabaseDefault() {
		NewBehaviorEvent view = event(BehaviorEventType.PRODUCT_VIEW).build();
		TransactionTemplate transaction = new TransactionTemplate(this.transactionManager);

		OffsetDateTime transactionStart = transaction.execute((status) -> {
			this.recorder.record(List.of(view));
			return this.jdbc.queryForObject("select now()", OffsetDateTime.class);
		});

		assertThat(receivedAt(view.id())).isEqualTo(transactionStart.toInstant());
	}

	@Test
	@DisplayName("ROC-117: record(events, receivedAt)은 묶음의 모든 이벤트에 지정한 receivedAt을 마이크로초로 잘라 저장한다")
	void storesGivenReceivedAt() {
		NewBehaviorEvent first = event(BehaviorEventType.PRODUCT_VIEW).build();
		NewBehaviorEvent second = event(BehaviorEventType.CART_ADD).build();
		Instant receivedAt = Instant.parse("2026-11-02T01:23:50.123456789Z");

		BehaviorEventRecordResult result = this.recorder.record(List.of(first, second), receivedAt);

		assertThat(result.saved()).containsExactly(first.id(), second.id());
		assertThat(receivedAt(first.id())).isEqualTo(Instant.parse("2026-11-02T01:23:50.123456Z"));
		assertThat(receivedAt(second.id())).isEqualTo(Instant.parse("2026-11-02T01:23:50.123456Z"));
		assertThat(occurredAt(first.id())).isEqualTo(OCCURRED_AT);
	}

	@Test
	@DisplayName("ROC-117: record(events, receivedAt)도 같은 중복 규칙을 따르고, 이미 저장된 id는 처음 receivedAt을 유지한다")
	void keepsFirstReceivedAtForDuplicate() {
		NewBehaviorEvent view = event(BehaviorEventType.PRODUCT_VIEW).build();
		Instant firstReceivedAt = Instant.parse("2026-11-02T01:23:50Z");
		this.recorder.record(List.of(view), firstReceivedAt);

		BehaviorEventRecordResult result = this.recorder.record(List.of(view, view),
				firstReceivedAt.plusSeconds(60));

		assertThat(result.saved()).isEmpty();
		assertThat(result.duplicates()).containsExactly(view.id(), view.id());
		assertThat(receivedAt(view.id())).isEqualTo(firstReceivedAt);
	}

	@Test
	@DisplayName("ROC-117: record(events, receivedAt)에 null을 넘기면 NullPointerException이다(DB 기본값은 record(events))")
	void rejectsNullReceivedAt() {
		NewBehaviorEvent view = event(BehaviorEventType.PRODUCT_VIEW).build();

		assertThatNullPointerException().isThrownBy(() -> this.recorder.record(List.of(view), null));
		assertThat(countRows(view.id())).isZero();
	}

	private Instant receivedAt(UUID id) {
		return this.jdbc
			.queryForObject("select \"receivedAt\" from \"behaviorEvent\" where id = ?", OffsetDateTime.class, id)
			.toInstant();
	}

	@Test
	@DisplayName("빈 묶음은 아무것도 저장하지 않고 빈 결과를 돌려준다")
	void returnsEmptyResultForEmptyBatch() {
		BehaviorEventRecordResult result = this.recorder.record(List.of());

		assertThat(result.saved()).isEmpty();
		assertThat(result.duplicates()).isEmpty();
	}

	private EventBuilder event(BehaviorEventType type) {
		return new EventBuilder(UUID.randomUUID(), type, this.consumerId, this.productId, this.categoryId);
	}

	private EventBuilder purchase(int quantity, UUID virtualOrderId) {
		EventBuilder builder = event(BehaviorEventType.VIRTUAL_PURCHASE);
		builder.quantity = quantity;
		builder.virtualOrderId = virtualOrderId;
		return builder;
	}

	private Map<String, Object> row(UUID id) {
		return this.jdbc.queryForMap("select * from \"behaviorEvent\" where id = ?", id);
	}

	private int countRows(UUID id) {
		return this.jdbc.queryForObject("select count(*) from \"behaviorEvent\" where id = ?", Integer.class, id);
	}

	private Instant occurredAt(UUID id) {
		return this.jdbc
			.queryForObject("select \"occurredAt\" from \"behaviorEvent\" where id = ?", OffsetDateTime.class, id)
			.toInstant();
	}

	private UUID insertConsumer() {
		return this.jdbc.queryForObject(
				"insert into consumer (nickname, \"ageGroup\", gender) values (?, '20대', '여') returning id", UUID.class,
				"소비자" + UUID.randomUUID().toString().substring(0, 8));
	}

	private int insertCategory() {
		return this.jdbc.queryForObject("insert into category (depth, name, \"naverCategoryCode\") values (1, ?, 'T-' || gen_random_uuid()) returning id",
				Integer.class, "카테고리-" + UUID.randomUUID());
	}

	private UUID insertProduct(int categoryId) {
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1) returning id
				""", UUID.class, "test/" + UUID.randomUUID() + ".png");
		return this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", name, price, "unitLabel", description, "mainProductImageId")
				values ('existing', ?, '테스트 상품', 15900, '1개', '설명', ?) returning id
				""", UUID.class, categoryId, imageId);
	}

	private UUID insertVirtualOrder(UUID consumerId) {
		return this.jdbc.queryForObject("""
				insert into "virtualOrder" ("orderNo", "consumerId", "purchasePath", "totalAmount")
				values (?, ?, 'direct', 47700) returning id
				""", UUID.class, "VO-" + UUID.randomUUID(), consumerId);
	}

	/**
	 * 재전송 이벤트에서 값 하나를 바꾼다. 다른 consumer·product·virtualOrder가 필요하면 테스트 인스턴스로 만든다.
	 */
	@FunctionalInterface
	interface ContentChange {

		void apply(JdbcBehaviorEventRecorderTests test, EventBuilder builder);

	}

	/**
	 * 기본값을 채운 이벤트를 만들고, 테스트에 필요한 값만 바꾼다.
	 */
	private static final class EventBuilder {

		private UUID id;

		private BehaviorEventType eventType;

		private UUID consumerId;

		private UUID productId;

		private int categoryId;

		private AgeGroup ageGroup = AgeGroup.TWENTIES;

		private Gender gender = Gender.FEMALE;

		private int presentedPrice = 15900;

		private Integer quantity;

		private UUID virtualOrderId;

		private Instant occurredAt = OCCURRED_AT;

		private EventBuilder(UUID id, BehaviorEventType eventType, UUID consumerId, UUID productId, int categoryId) {
			this.id = id;
			this.eventType = eventType;
			this.consumerId = consumerId;
			this.productId = productId;
			this.categoryId = categoryId;
		}

		private EventBuilder withId(UUID id) {
			this.id = id;
			return this;
		}

		private NewBehaviorEvent build() {
			return new NewBehaviorEvent(this.id, this.eventType, this.consumerId, this.productId, this.categoryId,
					this.ageGroup, this.gender, this.presentedPrice, this.quantity, this.virtualOrderId,
					this.occurredAt);
		}

	}

}
