package com.naeilmarket.rocket.event;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.common.web.RequestIdFilter;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 행동 이벤트 수집 API(API 명세서 §9, ADR-015)를 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 * 소비자·카테고리·상품·가상 주문은 테스트마다 새로 넣고, 이벤트 id도 매번 새로 만들어 다른 테스트 데이터와 섞이지 않게 한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class BehaviorEventApiTests {

	private static final String EVENTS = "/api/v1/events";

	private static final String OCCURRED_AT = "2026-10-20T05:58:10Z";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final BehaviorEventType VIEW = BehaviorEventType.PRODUCT_VIEW;

	private static final BehaviorEventType PURCHASE = BehaviorEventType.VIRTUAL_PURCHASE;

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	private UUID consumerId;

	private int categoryId;

	private UUID productId;

	private UUID orderId;

	@BeforeEach
	void createReferencedRows() {
		this.consumerId = insertConsumer("active");
		this.categoryId = insertCategory();
		this.productId = insertProduct(this.categoryId);
		this.orderId = insertVirtualOrder(this.consumerId);
	}

	// ===== 성공 =====

	@Test
	@DisplayName("소비자가 보낸 이벤트 묶음을 저장하고 202 saved(요청 순서)·duplicates를 돌려준다")
	void savesBatchAndReturnsAccepted() throws Exception {
		Map<String, Object> view = view();
		Map<String, Object> purchase = purchase(2);

		MvcResult result = send(this.consumerId, view, purchase).andExpect(status().isAccepted())
			.andExpect(jsonPath("$.length()").value(2))
			.andReturn();

		assertThat(ids(result, "$.saved")).containsExactly(idOf(view), idOf(purchase));
		assertThat(ids(result, "$.duplicates")).isEmpty();

		Map<String, Object> viewRow = row(idOf(view));
		assertThat(viewRow).containsEntry("eventType", "product_view")
			.containsEntry("consumerId", this.consumerId)
			.containsEntry("productId", this.productId)
			.containsEntry("categoryId", this.categoryId)
			.containsEntry("ageGroup", "20대")
			.containsEntry("gender", "여")
			.containsEntry("presentedPrice", 4500)
			.containsEntry("quantity", null)
			.containsEntry("virtualOrderId", null);
		assertThat(timestamp(idOf(view), "occurredAt")).isEqualTo(Instant.parse(OCCURRED_AT));
		assertThat(viewRow.get("receivedAt")).isNotNull();

		Map<String, Object> purchaseRow = row(idOf(purchase));
		assertThat(purchaseRow).containsEntry("eventType", "virtual_purchase")
			.containsEntry("consumerId", this.consumerId)
			.containsEntry("productId", this.productId)
			.containsEntry("categoryId", this.categoryId)
			.containsEntry("ageGroup", "20대")
			.containsEntry("gender", "여")
			.containsEntry("presentedPrice", 4500)
			.containsEntry("quantity", 2)
			.containsEntry("virtualOrderId", this.orderId);
		assertThat(purchaseRow.get("receivedAt")).isNotNull();
	}

	@ParameterizedTest(name = "{0}")
	@EnumSource(BehaviorEventType.class)
	@DisplayName("이벤트 4종을 모두 받는다")
	void acceptsEveryEventType(BehaviorEventType type) throws Exception {
		Map<String, Object> event = (type == BehaviorEventType.VIRTUAL_PURCHASE) ? purchase(1) : event(type);

		MvcResult result = send(this.consumerId, event).andExpect(status().isAccepted()).andReturn();

		assertThat(ids(result, "$.saved")).containsExactly(idOf(event));

		assertThat(row(idOf(event))).containsEntry("eventType", type.code());
	}

	@Test
	@DisplayName("클라이언트가 보낸 consumerId·ageGroup·gender·categoryId·receivedAt은 무시하고 서버 값으로 채운다")
	void ignoresClientSuppliedServerValues() throws Exception {
		UUID otherConsumerId = insertConsumer("active");
		int otherCategoryId = insertCategory();
		Map<String, Object> event = view();
		event.put("consumerId", otherConsumerId.toString());
		event.put("ageGroup", "40대");
		event.put("gender", "남");
		event.put("categoryId", otherCategoryId);
		event.put("receivedAt", "2000-01-01T00:00:00Z");

		send(this.consumerId, event).andExpect(status().isAccepted());

		Map<String, Object> row = row(idOf(event));
		assertThat(row).containsEntry("consumerId", this.consumerId)
			.containsEntry("ageGroup", "20대")
			.containsEntry("gender", "여")
			.containsEntry("categoryId", this.categoryId);
		assertThat(timestamp(idOf(event), "receivedAt")).isAfter(Instant.parse("2000-01-01T00:00:00Z"));
	}

	@Test
	@DisplayName("같은 이벤트를 그대로 다시 보내면 저장하지 않고 duplicates로 돌려준다")
	void resentEventIsDuplicate() throws Exception {
		Map<String, Object> event = view();
		send(this.consumerId, event).andExpect(status().isAccepted());

		MvcResult result = send(this.consumerId, event).andExpect(status().isAccepted()).andReturn();

		assertThat(ids(result, "$.saved")).isEmpty();
		assertThat(ids(result, "$.duplicates")).containsExactly(idOf(event));

		assertThat(countRows(idOf(event))).isOne();
	}

	// ===== 호출자 =====

	@ParameterizedTest(name = "{0}")
	@EnumSource(value = AccountRole.class, names = { "COMPANY", "OPERATOR" })
	@DisplayName("기업·운영자가 부르면 403 CONSUMER_ONLY이고 아무것도 저장하지 않는다")
	void rejectsNonConsumer(AccountRole role) throws Exception {
		Map<String, Object> event = view();

		MvcResult result = this.mvc.perform(as(request(event), UUID.randomUUID(), role)).andReturn();

		assertError(result, 403, ErrorCode.CONSUMER_ONLY);
		assertThat(countRows(idOf(event))).isZero();
	}

	@Test
	@DisplayName("비회원(토큰 없음)이 부르면 401 UNAUTHORIZED이고 아무것도 저장하지 않는다")
	void rejectsGuest() throws Exception {
		Map<String, Object> event = view();

		MvcResult result = this.mvc.perform(request(event)).andReturn();

		assertError(result, 401, ErrorCode.UNAUTHORIZED);
		assertThat(countRows(idOf(event))).isZero();
	}

	// ===== 소비자 상태 =====

	@Test
	@DisplayName("탈퇴한 소비자의 토큰이면 403 ACCOUNT_WITHDRAWN이고 아무것도 저장하지 않는다")
	void rejectsWithdrawnConsumer() throws Exception {
		UUID withdrawn = insertConsumer("withdrawn");
		Map<String, Object> event = view();

		MvcResult result = send(withdrawn, event).andReturn();

		assertError(result, 403, ErrorCode.ACCOUNT_WITHDRAWN);
		assertThat(countRows(idOf(event))).isZero();
	}

	@Test
	@DisplayName("토큰의 소비자 행이 없으면 401 UNAUTHORIZED이고 아무것도 저장하지 않는다")
	void rejectsUnknownConsumer() throws Exception {
		Map<String, Object> event = view();

		MvcResult result = send(UUID.randomUUID(), event).andReturn();

		assertError(result, 401, ErrorCode.UNAUTHORIZED);
		assertThat(countRows(idOf(event))).isZero();
	}

	// ===== 묶음 형식 =====

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "{}", "{\"events\":null}", "{\"events\":[]}", "{\"events\":\"x\"}",
			"{\"events\":{\"id\":\"x\"}}" })
	@DisplayName("events가 없거나 null·빈 배열·배열이 아니면 400 INVALID_EVENT이고 details.eventIds는 비어 있다")
	void rejectsMissingOrEmptyEvents(String body) throws Exception {
		MvcResult result = this.mvc.perform(as(requestWithBody(body), this.consumerId, AccountRole.CONSUMER))
			.andReturn();

		assertError(result, 400, ErrorCode.INVALID_EVENT);
		assertThat(ids(result, "$.error.details." + BehaviorEventRecorder.EVENT_IDS_DETAIL)).isEmpty();
		assertThat(detailKeys(result)).containsExactly(BehaviorEventRecorder.EVENT_IDS_DETAIL);
	}

	@Test
	@DisplayName("본문이 없으면 events가 없는 것으로 보고 400 INVALID_EVENT다")
	void rejectsMissingBody() throws Exception {
		MvcResult result = this.mvc
			.perform(as(post(EVENTS).contentType(MediaType.APPLICATION_JSON), this.consumerId, AccountRole.CONSUMER))
			.andReturn();

		assertError(result, 400, ErrorCode.INVALID_EVENT);
		assertThat(ids(result, "$.error.details." + BehaviorEventRecorder.EVENT_IDS_DETAIL)).isEmpty();
	}

	@Test
	@DisplayName("본문이 JSON이 아니면 공통 처리대로 400 INVALID_INPUT이다")
	void nonJsonBodyIsInvalidInput() throws Exception {
		MvcResult result = this.mvc
			.perform(as(requestWithBody("{\"events\": [ not json"), this.consumerId, AccountRole.CONSUMER))
			.andReturn();

		assertError(result, 400, ErrorCode.INVALID_INPUT);
	}

	// ===== 이벤트 필수값 =====

	static Stream<Arguments> invalidFields() {
		return Stream.of(
				// 공통 필드
				invalid("eventType 없음", VIEW, (e) -> e.remove("eventType")),
				invalid("eventType null", VIEW, (e) -> e.put("eventType", null)),
				invalid("eventType 4종 밖", VIEW, (e) -> e.put("eventType", "page_view")),
				invalid("eventType 대문자", VIEW, (e) -> e.put("eventType", "PRODUCT_VIEW")),
				invalid("eventType 숫자", VIEW, (e) -> e.put("eventType", 1)),
				invalid("productId 없음", VIEW, (e) -> e.remove("productId")),
				invalid("productId UUID 아님", VIEW, (e) -> e.put("productId", "product-1")),
				invalid("productId 숫자", VIEW, (e) -> e.put("productId", 123)),
				invalid("presentedPrice 없음", VIEW, (e) -> e.remove("presentedPrice")),
				invalid("presentedPrice null", VIEW, (e) -> e.put("presentedPrice", null)),
				invalid("presentedPrice 0", VIEW, (e) -> e.put("presentedPrice", 0)),
				invalid("presentedPrice 음수", VIEW, (e) -> e.put("presentedPrice", -4500)),
				invalid("presentedPrice 소수", VIEW, (e) -> e.put("presentedPrice", 4500.5)),
				invalid("presentedPrice 소수점 0", VIEW, (e) -> e.put("presentedPrice", 4500.0)),
				invalid("presentedPrice 문자열", VIEW, (e) -> e.put("presentedPrice", "4500")),
				invalid("presentedPrice 정수 범위 초과", VIEW, (e) -> e.put("presentedPrice", 2_147_483_648L)),
				invalid("occurredAt 없음", VIEW, (e) -> e.remove("occurredAt")),
				invalid("occurredAt 날짜만", VIEW, (e) -> e.put("occurredAt", "2026-10-20")),
				invalid("occurredAt 시간대 없음", VIEW, (e) -> e.put("occurredAt", "2026-10-20T05:58:10")),
				invalid("occurredAt 형식 아님", VIEW, (e) -> e.put("occurredAt", "어제 오후")),
				invalid("occurredAt 숫자(epoch)", VIEW, (e) -> e.put("occurredAt", 1_760_939_890)),
				// 가상 구매가 아닌 이벤트의 quantity·virtualOrderId
				invalid("product_view에 quantity", VIEW, (e) -> e.put("quantity", 1)),
				invalid("impression에 virtualOrderId", BehaviorEventType.IMPRESSION,
						(e) -> e.put("virtualOrderId", UUID.randomUUID().toString())),
				invalid("cart_add에 quantity", BehaviorEventType.CART_ADD, (e) -> e.put("quantity", 2)),
				// 가상 구매의 quantity·virtualOrderId
				invalid("virtual_purchase quantity 없음", PURCHASE, (e) -> e.remove("quantity")),
				invalid("virtual_purchase quantity null", PURCHASE, (e) -> e.put("quantity", null)),
				invalid("virtual_purchase quantity 0", PURCHASE, (e) -> e.put("quantity", 0)),
				invalid("virtual_purchase quantity 100", PURCHASE, (e) -> e.put("quantity", 100)),
				invalid("virtual_purchase quantity 소수", PURCHASE, (e) -> e.put("quantity", 1.5)),
				invalid("virtual_purchase quantity 문자열", PURCHASE, (e) -> e.put("quantity", "1")),
				invalid("virtual_purchase virtualOrderId 없음", PURCHASE, (e) -> e.remove("virtualOrderId")),
				invalid("virtual_purchase virtualOrderId UUID 아님", PURCHASE, (e) -> e.put("virtualOrderId", "VO-1")));
	}

	private static Arguments invalid(String name, BehaviorEventType type, EventChange change) {
		return Arguments.of(name, type, change);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidFields")
	@DisplayName("필수값이 없거나 형식이 틀린 이벤트가 있으면 400 INVALID_EVENT(details.eventIds = 그 id)이고 묶음 전체를 저장하지 않는다")
	void rejectsInvalidEvent(String name, BehaviorEventType type, EventChange change) throws Exception {
		Map<String, Object> valid = view();
		Map<String, Object> bad = (type == PURCHASE) ? purchase(1) : event(type);
		change.apply(bad);

		MvcResult result = send(this.consumerId, valid, bad).andReturn();

		assertError(result, 400, ErrorCode.INVALID_EVENT);
		assertThat(detailKeys(result)).containsExactly(BehaviorEventRecorder.EVENT_IDS_DETAIL);
		assertThat(ids(result, "$.error.details." + BehaviorEventRecorder.EVENT_IDS_DETAIL))
			.containsExactly(idOf(bad));
		assertThat(countRows(idOf(valid))).isZero();
		assertThat(countRows(idOf(bad))).isZero();
	}

	@Test
	@DisplayName("id를 읽을 수 없는 이벤트는 details.eventIndexes(0부터)에, 나머지 틀린 이벤트는 eventIds에 요청 순서대로 모두 담는다")
	void reportsEveryInvalidEventInRequestOrder() throws Exception {
		Map<String, Object> valid = view();
		Map<String, Object> badPrice = view();
		badPrice.put("presentedPrice", 0);
		Map<String, Object> noId = view();
		noId.remove("id");
		Map<String, Object> badType = view();
		badType.put("eventType", "click");
		Map<String, Object> notUuidId = view();
		notUuidId.put("id", "event-1");
		Map<String, Object> numericId = view();
		numericId.put("id", 7);
		Map<String, Object> nullId = view();
		nullId.put("id", null);

		MvcResult result = this.mvc
			.perform(as(request(Arrays.asList(valid, badPrice, noId, badType, notUuidId, null, "event", numericId,
					nullId)), this.consumerId, AccountRole.CONSUMER))
			.andReturn();

		assertError(result, 400, ErrorCode.INVALID_EVENT);
		assertThat(ids(result, "$.error.details." + BehaviorEventRecorder.EVENT_IDS_DETAIL))
			.containsExactly(idOf(badPrice), idOf(badType));
		List<Integer> indexes = JsonPath.read(body(result), "$.error.details.eventIndexes");
		assertThat(indexes).containsExactly(2, 4, 5, 6, 7, 8);
		assertThat(countRows(idOf(valid))).isZero();
	}

	@Test
	@DisplayName("경계값(가격 1, 수량 1·99)과 소수 초·시간대 오프셋이 있는 시각은 받는다")
	void acceptsBoundaryValues() throws Exception {
		Map<String, Object> cheapest = view();
		cheapest.put("presentedPrice", 1);
		Map<String, Object> one = purchase(1);
		Map<String, Object> max = purchase(99);
		Map<String, Object> fraction = view();
		fraction.put("occurredAt", "2026-10-20T05:58:10.123456Z");
		Map<String, Object> offset = view();
		offset.put("occurredAt", "2026-10-20T14:58:10+09:00");

		MvcResult result = send(this.consumerId, cheapest, one, max, fraction, offset)
			.andExpect(status().isAccepted())
			.andReturn();

		assertThat(ids(result, "$.saved")).containsExactly(idOf(cheapest), idOf(one), idOf(max), idOf(fraction),
				idOf(offset));
		assertThat(row(idOf(cheapest))).containsEntry("presentedPrice", 1);
		assertThat(row(idOf(max))).containsEntry("quantity", 99);
		assertThat(timestamp(idOf(fraction), "occurredAt")).isEqualTo(Instant.parse("2026-10-20T05:58:10.123456Z"));
		assertThat(timestamp(idOf(offset), "occurredAt")).isEqualTo(Instant.parse(OCCURRED_AT));
	}

	@Test
	@DisplayName("가상 구매가 아닌 이벤트의 quantity·virtualOrderId가 null이면 값이 없는 것으로 보고 받는다")
	void acceptsNullPurchaseFieldsOnOtherEvents() throws Exception {
		Map<String, Object> event = view();
		event.put("quantity", null);
		event.put("virtualOrderId", null);

		send(this.consumerId, event).andExpect(status().isAccepted());

		assertThat(row(idOf(event))).containsEntry("quantity", null).containsEntry("virtualOrderId", null);
	}

	// ===== 참조 확인 =====

	@Test
	@DisplayName("없는 상품을 가리키는 이벤트가 있으면 400 INVALID_EVENT(그 이벤트 id 모두, 요청 순서)이고 묶음 전체를 저장하지 않는다")
	void rejectsUnknownProduct() throws Exception {
		Map<String, Object> valid = view();
		Map<String, Object> unknownView = view();
		unknownView.put("productId", UUID.randomUUID().toString());
		Map<String, Object> unknownPurchase = purchase(1);
		unknownPurchase.put("productId", UUID.randomUUID().toString());

		MvcResult result = send(this.consumerId, unknownPurchase, valid, unknownView).andReturn();

		assertError(result, 400, ErrorCode.INVALID_EVENT);
		assertThat(detailKeys(result)).containsExactly(BehaviorEventRecorder.EVENT_IDS_DETAIL);
		assertThat(ids(result, "$.error.details." + BehaviorEventRecorder.EVENT_IDS_DETAIL))
			.containsExactly(idOf(unknownPurchase), idOf(unknownView));
		assertThat(countRows(idOf(valid))).isZero();
	}

	@Test
	@DisplayName("숨김(hidden) 상품의 이벤트는 이번 범위에서 막지 않는다")
	void acceptsHiddenProduct() throws Exception {
		this.jdbc.update("update product set status = 'hidden' where id = ?", this.productId);
		Map<String, Object> event = view();

		send(this.consumerId, event).andExpect(status().isAccepted());

		assertThat(countRows(idOf(event))).isOne();
	}

	@Test
	@DisplayName("categoryId는 받은 시점의 상품 카테고리로 채운다")
	void fillsCategoryAtReceiptTime() throws Exception {
		int movedCategoryId = insertCategory();
		this.jdbc.update("update product set \"categoryId\" = ? where id = ?", movedCategoryId, this.productId);
		Map<String, Object> event = view();

		send(this.consumerId, event).andExpect(status().isAccepted());

		assertThat(row(idOf(event))).containsEntry("categoryId", movedCategoryId);
	}

	@Test
	@DisplayName("없는 가상 주문과 다른 소비자의 가상 주문은 같은 400 INVALID_EVENT로 거부해 주문이 있는지 드러내지 않는다")
	void rejectsUnknownOrOthersOrderAlike() throws Exception {
		Map<String, Object> unknownOrder = purchase(1);
		unknownOrder.put("virtualOrderId", UUID.randomUUID().toString());
		Map<String, Object> othersOrder = purchase(1);
		othersOrder.put("virtualOrderId", insertVirtualOrder(insertConsumer("active")).toString());

		MvcResult unknown = send(this.consumerId, unknownOrder).andReturn();
		MvcResult others = send(this.consumerId, othersOrder).andReturn();

		assertError(unknown, 400, ErrorCode.INVALID_EVENT);
		assertError(others, 400, ErrorCode.INVALID_EVENT);
		Map<String, Object> unknownDetails = JsonPath.read(body(unknown), "$.error.details");
		Map<String, Object> othersDetails = JsonPath.read(body(others), "$.error.details");
		assertThat(unknownDetails)
			.isEqualTo(Map.of(BehaviorEventRecorder.EVENT_IDS_DETAIL, List.of(idOf(unknownOrder))));
		assertThat(othersDetails).isEqualTo(Map.of(BehaviorEventRecorder.EVENT_IDS_DETAIL, List.of(idOf(othersOrder))));
		assertThat(countRows(idOf(unknownOrder))).isZero();
		assertThat(countRows(idOf(othersOrder))).isZero();
	}

	@Test
	@DisplayName("상품·가상 주문 참조가 틀린 이벤트를 한 오류에 요청 순서대로 모두 담고 묶음 전체를 저장하지 않는다")
	void reportsEveryBrokenReferenceInRequestOrder() throws Exception {
		Map<String, Object> valid = purchase(1);
		Map<String, Object> othersOrder = purchase(1);
		othersOrder.put("virtualOrderId", insertVirtualOrder(insertConsumer("active")).toString());
		Map<String, Object> unknownProduct = view();
		unknownProduct.put("productId", UUID.randomUUID().toString());

		MvcResult result = send(this.consumerId, othersOrder, valid, unknownProduct).andReturn();

		assertError(result, 400, ErrorCode.INVALID_EVENT);
		assertThat(ids(result, "$.error.details." + BehaviorEventRecorder.EVENT_IDS_DETAIL))
			.containsExactly(idOf(othersOrder), idOf(unknownProduct));
		assertThat(countRows(idOf(valid))).isZero();
	}

	@Test
	@DisplayName("같은 가상 주문을 가리키는 여러 구매 이벤트를 함께 받는다")
	void acceptsSeveralPurchasesOfSameOrder() throws Exception {
		Map<String, Object> first = purchase(1);
		Map<String, Object> second = purchase(3);

		MvcResult result = send(this.consumerId, first, second).andExpect(status().isAccepted()).andReturn();

		assertThat(ids(result, "$.saved")).containsExactly(idOf(first), idOf(second));
	}

	// ===== 도우미 =====

	private Map<String, Object> event(BehaviorEventType type) {
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("id", UUID.randomUUID().toString());
		event.put("eventType", type.code());
		event.put("productId", this.productId.toString());
		event.put("presentedPrice", 4500);
		event.put("occurredAt", OCCURRED_AT);
		return event;
	}

	private Map<String, Object> view() {
		return event(BehaviorEventType.PRODUCT_VIEW);
	}

	private Map<String, Object> purchase(int quantity) {
		Map<String, Object> event = event(BehaviorEventType.VIRTUAL_PURCHASE);
		event.put("quantity", quantity);
		event.put("virtualOrderId", this.orderId.toString());
		return event;
	}

	private static String idOf(Map<String, Object> event) {
		return (String) event.get("id");
	}

	@SafeVarargs
	private ResultActions send(UUID consumerId, Map<String, Object>... events) throws Exception {
		return this.mvc.perform(as(request(events), consumerId, AccountRole.CONSUMER));
	}

	@SafeVarargs
	private static MockHttpServletRequestBuilder request(Map<String, Object>... events) {
		return request(Arrays.asList(events));
	}

	private static MockHttpServletRequestBuilder request(List<?> events) {
		return requestWithBody(JSON.writeValueAsString(Map.of("events", events)));
	}

	private static MockHttpServletRequestBuilder requestWithBody(String body) {
		return post(EVENTS).contentType(MediaType.APPLICATION_JSON).content(body);
	}

	private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, UUID accountId,
			AccountRole role) {
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.tokens.issueAccessToken(accountId, role));
	}

	private Map<String, Object> row(String eventId) {
		return this.jdbc.queryForMap("select * from \"behaviorEvent\" where id = ?", UUID.fromString(eventId));
	}

	private int countRows(String eventId) {
		return this.jdbc.queryForObject("select count(*) from \"behaviorEvent\" where id = ?", Integer.class,
				UUID.fromString(eventId));
	}

	private Instant timestamp(String eventId, String column) {
		return this.jdbc
			.queryForObject("select \"" + column + "\" from \"behaviorEvent\" where id = ?", OffsetDateTime.class,
					UUID.fromString(eventId))
			.toInstant();
	}

	private UUID insertConsumer(String status) {
		return this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender, status) values (?, '20대', '여', ?) returning id
				""", UUID.class, "소비자" + UUID.randomUUID().toString().substring(0, 8), status);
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
				values ('existing', ?, '테스트 상품', 4500, '1개', '설명', ?) returning id
				""", UUID.class, categoryId, imageId);
	}

	private UUID insertVirtualOrder(UUID consumerId) {
		return this.jdbc.queryForObject("""
				insert into "virtualOrder" ("orderNo", "consumerId", "purchasePath", "totalAmount")
				values (?, ?, 'direct', 9000) returning id
				""", UUID.class, "VO-" + UUID.randomUUID(), consumerId);
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString();
	}

	private static List<String> ids(MvcResult result, String path) throws Exception {
		return JsonPath.read(body(result), path);
	}

	/**
	 * 정상 이벤트 하나를 틀리게 바꾼다.
	 */
	@FunctionalInterface
	interface EventChange {

		void apply(Map<String, Object> event);

	}

	private static Set<String> detailKeys(MvcResult result) throws Exception {
		Map<String, Object> details = JsonPath.read(body(result), "$.error.details");
		return details.keySet();
	}

	private static void assertError(MvcResult result, int status, ErrorCode code) throws Exception {
		assertThat(result.getResponse().getStatus()).isEqualTo(status);
		assertThat(result.getResponse().getContentType()).startsWith("application/json");
		String requestId = result.getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(requestId).startsWith("req_");
		String body = body(result);
		assertThat((String) JsonPath.read(body, "$.error.code")).isEqualTo(code.name());
		assertThat((String) JsonPath.read(body, "$.error.message")).isEqualTo(code.message());
		assertThat((String) JsonPath.read(body, "$.error.requestId")).isEqualTo(requestId);
	}

}
