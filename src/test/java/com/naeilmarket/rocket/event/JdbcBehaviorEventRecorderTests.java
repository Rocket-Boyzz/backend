package com.naeilmarket.rocket.event;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.consumer.AgeGroup;
import com.naeilmarket.rocket.consumer.Gender;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
	@DisplayName("서버가 채우는 연령대·성별·카테고리가 바뀌어도 같은 이벤트로 보고 기존 행을 유지한다")
	void ignoresServerFilledValuesWhenComparing() {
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
	@DisplayName("같은 id인데 비교 대상 값이 다르면 EVENT_ID_CONFLICT로 거부하고 묶음 전체를 저장하지 않는다")
	void rejectsSameIdWithDifferentContent(String changedField, ContentChange change) {
		NewBehaviorEvent original = purchase(2, insertVirtualOrder(this.consumerId)).build();
		this.recorder.record(List.of(original));
		Map<String, Object> before = row(original.id());
		EventBuilder resent = purchase(2, original.virtualOrderId()).withId(original.id());
		change.apply(this, resent);
		NewBehaviorEvent newView = event(BehaviorEventType.PRODUCT_VIEW).build();

		assertThatThrownBy(() -> this.recorder.record(List.of(newView, resent.build())))
			.isInstanceOfSatisfying(BusinessException.class, (ex) -> {
				assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.EVENT_ID_CONFLICT);
				assertThat(ex.getDetails()).containsExactly(
						Map.entry(BehaviorEventRecorder.EVENT_IDS_DETAIL, List.of(original.id().toString())));
			});
		assertThat(row(original.id())).isEqualTo(before);
		assertThat(countRows(newView.id())).isZero();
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
	@DisplayName("충돌한 id가 여럿이면 모두 요청 순서대로 details에 담는다")
	void reportsEveryConflictingId() {
		NewBehaviorEvent first = event(BehaviorEventType.IMPRESSION).build();
		NewBehaviorEvent second = event(BehaviorEventType.IMPRESSION).build();
		NewBehaviorEvent same = event(BehaviorEventType.IMPRESSION).build();
		this.recorder.record(List.of(first, second, same));
		EventBuilder changedSecond = event(BehaviorEventType.IMPRESSION).withId(second.id());
		changedSecond.presentedPrice = 100;
		EventBuilder changedFirst = event(BehaviorEventType.IMPRESSION).withId(first.id());
		changedFirst.presentedPrice = 200;

		assertThatThrownBy(() -> this.recorder.record(List.of(changedSecond.build(), same, changedFirst.build())))
			.isInstanceOfSatisfying(BusinessException.class,
					(ex) -> assertThat(ex.getDetails()).containsEntry(BehaviorEventRecorder.EVENT_IDS_DETAIL,
							List.of(second.id().toString(), first.id().toString())));
	}

	@Test
	@DisplayName("occurredAt은 DB 정밀도인 마이크로초까지만 저장하고, 그보다 작은 차이는 같은 이벤트로 본다")
	void comparesOccurredAtInMicroseconds() {
		EventBuilder original = event(BehaviorEventType.PRODUCT_VIEW);
		original.occurredAt = Instant.parse("2026-11-02T01:23:45.123456789Z");
		NewBehaviorEvent saved = original.build();
		this.recorder.record(List.of(saved));
		EventBuilder resent = event(BehaviorEventType.PRODUCT_VIEW).withId(saved.id());
		resent.occurredAt = Instant.parse("2026-11-02T01:23:45.123456001Z");

		BehaviorEventRecordResult result = this.recorder.record(List.of(resent.build()));

		assertThat(occurredAt(saved.id())).isEqualTo(Instant.parse("2026-11-02T01:23:45.123456Z"));
		assertThat(result.duplicates()).containsExactly(saved.id());
	}

	@Test
	@DisplayName("occurredAt이 1마이크로초라도 다르면 EVENT_ID_CONFLICT로 거부한다")
	void rejectsOccurredAtDifferentByOneMicrosecond() {
		EventBuilder original = event(BehaviorEventType.PRODUCT_VIEW);
		original.occurredAt = Instant.parse("2026-11-02T01:23:45.123456Z");
		NewBehaviorEvent saved = original.build();
		this.recorder.record(List.of(saved));
		EventBuilder resent = event(BehaviorEventType.PRODUCT_VIEW).withId(saved.id());
		resent.occurredAt = Instant.parse("2026-11-02T01:23:45.123457Z");

		assertThatThrownBy(() -> this.recorder.record(List.of(resent.build())))
			.isInstanceOfSatisfying(BusinessException.class,
					(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.EVENT_ID_CONFLICT));
	}

	@Test
	@DisplayName("한 묶음 안에 같은 id가 두 번 이상 있으면 INVALID_EVENT로 묶음 전체를 거부한다")
	void rejectsRepeatedIdInBatch() {
		NewBehaviorEvent newView = event(BehaviorEventType.PRODUCT_VIEW).build();
		NewBehaviorEvent repeated = event(BehaviorEventType.IMPRESSION).build();
		NewBehaviorEvent tripled = event(BehaviorEventType.IMPRESSION).build();

		assertThatThrownBy(() -> this.recorder
			.record(List.of(tripled, newView, repeated, tripled, repeated, tripled)))
			.isInstanceOfSatisfying(BusinessException.class, (ex) -> {
				assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_EVENT);
				assertThat(ex.getDetails()).containsExactly(Map.entry(BehaviorEventRecorder.EVENT_IDS_DETAIL,
						List.of(tripled.id().toString(), repeated.id().toString())));
			});
		assertThat(countRows(newView.id())).isZero();
		assertThat(countRows(repeated.id())).isZero();
		assertThat(countRows(tripled.id())).isZero();
	}

	@Test
	@DisplayName("묶음 안 중복 id는 내용이 같아도 거부한다")
	void rejectsRepeatedIdEvenWithSameContent() {
		NewBehaviorEvent view = event(BehaviorEventType.PRODUCT_VIEW).build();

		assertThatThrownBy(() -> this.recorder.record(List.of(view, view)))
			.isInstanceOfSatisfying(BusinessException.class,
					(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_EVENT));
		assertThat(countRows(view.id())).isZero();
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
		return this.jdbc.queryForObject("insert into category (depth, name) values (1, ?) returning id",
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
