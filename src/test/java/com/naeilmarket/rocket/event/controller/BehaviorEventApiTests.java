package com.naeilmarket.rocket.event.controller;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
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
import com.naeilmarket.rocket.event.entity.BehaviorEventType;
import com.naeilmarket.rocket.event.persistence.BehaviorEventRecorder;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-115 행동 이벤트 수집 API(API 명세서 §9, ADR-015·ADR-028)를 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 * 호출자·소비자 상태·서버 값 채우기·필수값 검사·상품 참조 확인·virtual_purchase 거절과 묶음 전체 거부를 본다.
 * <p>
 * TC 시나리오로 확인하는 동작(연결 코드 bdd/EventSteps)은 다음과 같다.
 * <ul>
 * <li>TC-EVT-001 "소비자 행동 하나는 공통 속성과 함께 이벤트 1건으로 저장된다"(상세 조회·장바구니 담기·가상 구매)와 "클라이언트가
 * 보낸 연령대·성별은 무시하고 프로필 값을 저장한다"(features/event.feature)</li>
 * <li>TC-EVT-003 같은 이벤트 id 재전송·묶음 안 같은 id·재전송이 처음 값을 바꾸지 않음(features/event.feature)</li>
 * <li>TC-REG-007 "승인 전 상품에 대한 행동 이벤트는 저장하지 않는다"(features/product-register.feature)</li>
 * </ul>
 * 이 테스트는 시나리오가 없는 동작을 덮는다. 위 시나리오와 겹치는 사례(클라이언트 값 무시, 재전송 duplicates, 없는 상품)도
 * 응답 형식·저장 컬럼까지 보려고 남겨 둔다.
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
		Map<String, Object> cartAdd = event(BehaviorEventType.CART_ADD);
		cartAdd.put("presentedPrice", 3900);

		MvcResult result = send(this.consumerId, view, cartAdd).andExpect(status().isAccepted())
			.andExpect(jsonPath("$.length()").value(2))
			.andReturn();

		assertThat(ids(result, "$.saved")).containsExactly(idOf(view), idOf(cartAdd));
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

		Map<String, Object> cartAddRow = row(idOf(cartAdd));
		assertThat(cartAddRow).containsEntry("eventType", "cart_add")
			.containsEntry("consumerId", this.consumerId)
			.containsEntry("productId", this.productId)
			.containsEntry("categoryId", this.categoryId)
			.containsEntry("ageGroup", "20대")
			.containsEntry("gender", "여")
			.containsEntry("presentedPrice", 3900)
			.containsEntry("quantity", null)
			.containsEntry("virtualOrderId", null);
		assertThat(cartAddRow.get("receivedAt")).isNotNull();
	}

	@ParameterizedTest(name = "{0}")
	@EnumSource(value = BehaviorEventType.class, names = "VIRTUAL_PURCHASE", mode = EnumSource.Mode.EXCLUDE)
	@DisplayName("impression·product_view·cart_add 3종을 받는다")
	void acceptsCollectableEventTypes(BehaviorEventType type) throws Exception {
		Map<String, Object> event = event(type);

		MvcResult result = send(this.consumerId, event).andExpect(status().isAccepted()).andReturn();

		assertThat(ids(result, "$.saved")).containsExactly(idOf(event));

		assertThat(row(idOf(event))).containsEntry("eventType", type.code());
	}

	@Test
	@DisplayName("ROC-133: impression은 보낸 공통 값과 서버가 채운 consumerId·ageGroup·gender·categoryId·receivedAt과 함께 저장된다")
	void savesImpressionWithCommonAndServerValues() throws Exception {
		Map<String, Object> impression = event(BehaviorEventType.IMPRESSION);

		MvcResult result = send(this.consumerId, impression).andExpect(status().isAccepted()).andReturn();

		assertThat(ids(result, "$.saved")).containsExactly(idOf(impression));
		assertThat(ids(result, "$.duplicates")).isEmpty();

		Map<String, Object> row = row(idOf(impression));
		assertThat(row).containsEntry("eventType", "impression")
			.containsEntry("consumerId", this.consumerId)
			.containsEntry("productId", this.productId)
			.containsEntry("categoryId", this.categoryId)
			.containsEntry("ageGroup", "20대")
			.containsEntry("gender", "여")
			.containsEntry("presentedPrice", 4500)
			.containsEntry("quantity", null)
			.containsEntry("virtualOrderId", null);
		assertThat(timestamp(idOf(impression), "occurredAt")).isEqualTo(Instant.parse(OCCURRED_AT));
		assertThat(row.get("receivedAt")).isNotNull();
	}

	/**
	 * 목록 한 화면에 보인 상품마다 impression 1건(ADR-015). 상품마다 카테고리·제시 가격을 다르게 두어 각 행이 자기 상품의 값으로
	 * 저장되는지 본다.
	 */
	@Test
	@DisplayName("ROC-133: 목록 한 화면의 상품들을 impression 한 묶음으로 보내면 상품마다 1건씩 그 상품의 값으로 저장된다")
	void savesOneImpressionPerListedProduct() throws Exception {
		int otherCategoryId = insertCategory();
		UUID secondProductId = insertProduct(otherCategoryId);
		UUID thirdProductId = insertProduct(this.categoryId);
		Map<String, Object> first = impressionOf(this.productId, 4500);
		Map<String, Object> second = impressionOf(secondProductId, 3900);
		Map<String, Object> third = impressionOf(thirdProductId, 2900);

		MvcResult result = this.mvc
			.perform(as(request(List.of(first, second, third)), this.consumerId, AccountRole.CONSUMER))
			.andExpect(status().isAccepted())
			.andReturn();

		assertThat(ids(result, "$.saved")).containsExactly(idOf(first), idOf(second), idOf(third));
		assertThat(ids(result, "$.duplicates")).isEmpty();
		assertThat(this.jdbc.queryForObject("""
				select count(*) from "behaviorEvent" where "consumerId" = ? and "eventType" = 'impression'
				""", Integer.class, this.consumerId)).isEqualTo(3);
		assertThat(row(idOf(first))).containsEntry("productId", this.productId)
			.containsEntry("categoryId", this.categoryId)
			.containsEntry("presentedPrice", 4500);
		assertThat(row(idOf(second))).containsEntry("productId", secondProductId)
			.containsEntry("categoryId", otherCategoryId)
			.containsEntry("presentedPrice", 3900);
		assertThat(row(idOf(third))).containsEntry("productId", thirdProductId)
			.containsEntry("categoryId", this.categoryId)
			.containsEntry("presentedPrice", 2900);
	}

	/**
	 * 목록을 다시 열어 같은 상품이 또 노출된 경우. 같은 소비자·상품의 impression을 서버가 따로 거르는 규칙은 문서에 없어, 지금
	 * 동작(중복은 이벤트 id로만 막는다, ADR-026)을 확인만 한다. 규칙이 정해지면 이 테스트를 고친다.
	 */
	@Test
	@DisplayName("ROC-133: 같은 소비자·상품의 impression도 이벤트 id가 다르면 따로 저장한다(중복은 이벤트 id로만 막는다)")
	void savesRepeatedImpressionWithNewId() throws Exception {
		Map<String, Object> firstScreen = event(BehaviorEventType.IMPRESSION);
		Map<String, Object> secondScreen = event(BehaviorEventType.IMPRESSION);
		send(this.consumerId, firstScreen).andExpect(status().isAccepted());

		MvcResult result = send(this.consumerId, secondScreen).andExpect(status().isAccepted()).andReturn();

		assertThat(ids(result, "$.saved")).containsExactly(idOf(secondScreen));
		assertThat(ids(result, "$.duplicates")).isEmpty();
		assertThat(this.jdbc.queryForObject("""
				select count(*) from "behaviorEvent"
				where "consumerId" = ? and "productId" = ? and "eventType" = 'impression'
				""", Integer.class, this.consumerId, this.productId)).isEqualTo(2);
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

	@Test
	@DisplayName("ROC-131: 이미 저장된 id는 내용을 비교하지 않아 없는 상품을 가리키도록 바꿔 보내도 상품 확인 없이 duplicates이고 행은 그대로다(공통 ADR-026 결정 1)")
	void storedIdIsDuplicateBeforeProductCheck() throws Exception {
		Map<String, Object> event = view();
		send(this.consumerId, event).andExpect(status().isAccepted());
		Map<String, Object> before = row(idOf(event));
		event.put("productId", UUID.randomUUID().toString());

		MvcResult result = send(this.consumerId, event).andExpect(status().isAccepted()).andReturn();

		assertThat(ids(result, "$.saved")).isEmpty();
		assertThat(ids(result, "$.duplicates")).containsExactly(idOf(event));
		assertThat(row(idOf(event))).isEqualTo(before);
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
	@DisplayName("탈퇴한 소비자가 형식이 틀린 묶음을 보내도 입력 검사보다 먼저 403 ACCOUNT_WITHDRAWN이다")
	void withdrawnCheckedBeforeInput() throws Exception {
		UUID withdrawn = insertConsumer("withdrawn");
		Map<String, Object> bad = view();
		bad.put("presentedPrice", 0);

		MvcResult result = send(withdrawn, bad).andReturn();

		assertError(result, 403, ErrorCode.ACCOUNT_WITHDRAWN);
		assertThat(countRows(idOf(bad))).isZero();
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
				invalid("eventType 3종 밖", VIEW, (e) -> e.put("eventType", "page_view")),
				invalid("eventType 대문자", VIEW, (e) -> e.put("eventType", "PRODUCT_VIEW")),
				invalid("eventType 숫자", VIEW, (e) -> e.put("eventType", 1)),
				invalid("productId 없음", VIEW, (e) -> e.remove("productId")),
				invalid("productId UUID 아님", VIEW, (e) -> e.put("productId", "product-1")),
				invalid("productId 자리수가 모자란 UUID", VIEW, (e) -> e.put("productId", "1-1-1-1-1")),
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
				invalid("occurredAt 연도 9999 초과", VIEW, (e) -> e.put("occurredAt", "+300000-01-01T00:00:00Z")),
				invalid("occurredAt 연도 10000", VIEW, (e) -> e.put("occurredAt", "+10000-01-01T00:00:00Z")),
				invalid("occurredAt 연도 0000", VIEW, (e) -> e.put("occurredAt", "0000-12-31T23:59:59Z")),
				invalid("occurredAt 음수 연도", VIEW, (e) -> e.put("occurredAt", "-0001-01-01T00:00:00Z")),
				invalid("occurredAt UTC로 10000년", VIEW, (e) -> e.put("occurredAt", "9999-12-31T23:00:00-05:00")),
				invalid("occurredAt UTC로 0000년", VIEW, (e) -> e.put("occurredAt", "0001-01-01T08:00:00+09:00")),
				// quantity·virtualOrderId는 어떤 이벤트에도 받지 않는다(ADR-028)
				invalid("product_view에 quantity", VIEW, (e) -> e.put("quantity", 1)),
				invalid("product_view에 virtualOrderId", VIEW,
						(e) -> e.put("virtualOrderId", UUID.randomUUID().toString())),
				invalid("impression에 virtualOrderId", BehaviorEventType.IMPRESSION,
						(e) -> e.put("virtualOrderId", UUID.randomUUID().toString())),
				invalid("cart_add에 quantity", BehaviorEventType.CART_ADD, (e) -> e.put("quantity", 2)),
				invalid("cart_add에 quantity 문자열", BehaviorEventType.CART_ADD, (e) -> e.put("quantity", "2")));
	}

	private static Arguments invalid(String name, BehaviorEventType type, EventChange change) {
		return Arguments.of(name, type, change);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidFields")
	@DisplayName("필수값이 없거나 형식이 틀린 이벤트가 있으면 400 INVALID_EVENT(details.eventIds = 그 id)이고 묶음 전체를 저장하지 않는다")
	void rejectsInvalidEvent(String name, BehaviorEventType type, EventChange change) throws Exception {
		Map<String, Object> valid = view();
		Map<String, Object> bad = event(type);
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
	@DisplayName("id가 자리수가 모자란 UUID(1-1-1-1-1)이거나 빈 문자열이면 id를 읽을 수 없는 것으로 보고 eventIndexes에 담는다")
	void reportsNonCanonicalOrEmptyIdsByIndex() throws Exception {
		Map<String, Object> valid = view();
		Map<String, Object> shortId = view();
		shortId.put("id", "1-1-1-1-1");
		Map<String, Object> emptyId = view();
		emptyId.put("id", "");

		MvcResult result = send(this.consumerId, valid, shortId, emptyId).andReturn();

		assertError(result, 400, ErrorCode.INVALID_EVENT);
		assertThat(ids(result, "$.error.details." + BehaviorEventRecorder.EVENT_IDS_DETAIL)).isEmpty();
		List<Integer> indexes = JsonPath.read(body(result), "$.error.details.eventIndexes");
		assertThat(indexes).containsExactly(1, 2);
		assertThat(countRows(idOf(valid))).isZero();
	}

	@Test
	@DisplayName("경계값(가격 1·int 최댓값)과 소수 초·시간대 오프셋이 있는 시각은 받는다")
	void acceptsBoundaryValues() throws Exception {
		Map<String, Object> cheapest = view();
		cheapest.put("presentedPrice", 1);
		Map<String, Object> priciest = view();
		priciest.put("presentedPrice", Integer.MAX_VALUE);
		Map<String, Object> fraction = view();
		fraction.put("occurredAt", "2026-10-20T05:58:10.123456Z");
		Map<String, Object> offset = view();
		offset.put("occurredAt", "2026-10-20T14:58:10+09:00");

		MvcResult result = send(this.consumerId, cheapest, priciest, fraction, offset)
			.andExpect(status().isAccepted())
			.andReturn();

		assertThat(ids(result, "$.saved")).containsExactly(idOf(cheapest), idOf(priciest), idOf(fraction),
				idOf(offset));
		assertThat(row(idOf(cheapest))).containsEntry("presentedPrice", 1);
		assertThat(row(idOf(priciest))).containsEntry("presentedPrice", Integer.MAX_VALUE);
		assertThat(timestamp(idOf(fraction), "occurredAt")).isEqualTo(Instant.parse("2026-10-20T05:58:10.123456Z"));
		assertThat(timestamp(idOf(offset), "occurredAt")).isEqualTo(Instant.parse(OCCURRED_AT));
	}

	@Test
	@DisplayName("occurredAt은 연도 0001~9999 안이면 미래·과거 제한 없이 받는다")
	void acceptsOccurredAtWithinStorableYears() throws Exception {
		Map<String, Object> earliest = view();
		earliest.put("occurredAt", "0001-01-01T00:00:00Z");
		Map<String, Object> latest = view();
		latest.put("occurredAt", "9999-12-31T23:59:59.999999Z");

		send(this.consumerId, earliest, latest).andExpect(status().isAccepted());

		assertThat(timestamp(idOf(earliest), "occurredAt")).isEqualTo(Instant.parse("0001-01-01T00:00:00Z"));
		assertThat(timestamp(idOf(latest), "occurredAt")).isEqualTo(Instant.parse("9999-12-31T23:59:59.999999Z"));
	}

	@Test
	@DisplayName("quantity·virtualOrderId가 JSON null이면 값이 없는 것으로 보고 받는다")
	void acceptsNullPurchaseFieldsOnOtherEvents() throws Exception {
		Map<String, Object> event = view();
		event.put("quantity", null);
		event.put("virtualOrderId", null);

		send(this.consumerId, event).andExpect(status().isAccepted());

		assertThat(row(idOf(event))).containsEntry("quantity", null).containsEntry("virtualOrderId", null);
	}

	// ===== 가상 구매 (ADR-028) =====

	@Test
	@DisplayName("virtual_purchase는 다른 값이 모두 맞아도(본인 가상 주문) 400 INVALID_EVENT(details.eventIds = 그 id)이고 저장하지 않는다")
	void rejectsVirtualPurchase() throws Exception {
		Map<String, Object> purchase = purchase(1);

		MvcResult result = send(this.consumerId, purchase).andReturn();

		assertError(result, 400, ErrorCode.INVALID_EVENT);
		assertThat(detailKeys(result)).containsExactly(BehaviorEventRecorder.EVENT_IDS_DETAIL);
		assertThat(ids(result, "$.error.details." + BehaviorEventRecorder.EVENT_IDS_DETAIL))
			.containsExactly(idOf(purchase));
		assertThat(countRows(idOf(purchase))).isZero();
	}

	@Test
	@DisplayName("정상 이벤트와 virtual_purchase가 섞인 묶음은 전체를 거절하고 아무것도 저장하지 않는다")
	void rejectsWholeBatchContainingVirtualPurchase() throws Exception {
		Map<String, Object> view = view();
		Map<String, Object> purchase = purchase(2);
		Map<String, Object> cartAdd = event(BehaviorEventType.CART_ADD);

		MvcResult result = send(this.consumerId, view, purchase, cartAdd).andReturn();

		assertError(result, 400, ErrorCode.INVALID_EVENT);
		assertThat(ids(result, "$.error.details." + BehaviorEventRecorder.EVENT_IDS_DETAIL))
			.containsExactly(idOf(purchase));
		assertThat(countRows(idOf(view))).isZero();
		assertThat(countRows(idOf(purchase))).isZero();
		assertThat(countRows(idOf(cartAdd))).isZero();
	}

	@Test
	@DisplayName("virtual_purchase는 같은 묶음의 다른 형식 오류와 함께 eventIds·eventIndexes에 요청 순서대로 담는다")
	void reportsVirtualPurchaseWithOtherInvalidEvents() throws Exception {
		Map<String, Object> purchase = purchase(1);
		Map<String, Object> badPrice = view();
		badPrice.put("presentedPrice", 0);
		Map<String, Object> purchaseWithoutId = purchase(1);
		purchaseWithoutId.remove("id");
		Map<String, Object> barePurchase = event(PURCHASE);
		Map<String, Object> valid = view();

		MvcResult result = send(this.consumerId, purchase, badPrice, purchaseWithoutId, barePurchase, valid)
			.andReturn();

		assertError(result, 400, ErrorCode.INVALID_EVENT);
		assertThat(ids(result, "$.error.details." + BehaviorEventRecorder.EVENT_IDS_DETAIL))
			.containsExactly(idOf(purchase), idOf(badPrice), idOf(barePurchase));
		List<Integer> indexes = JsonPath.read(body(result), "$.error.details.eventIndexes");
		assertThat(indexes).containsExactly(2);
		assertThat(countRows(idOf(valid))).isZero();
	}

	// ===== 참조 확인 =====

	@Test
	@DisplayName("없는 상품을 가리키는 이벤트가 있으면 400 INVALID_EVENT(그 이벤트 id 모두, 요청 순서)이고 묶음 전체를 저장하지 않는다")
	void rejectsUnknownProduct() throws Exception {
		Map<String, Object> valid = view();
		Map<String, Object> unknownView = view();
		unknownView.put("productId", UUID.randomUUID().toString());
		Map<String, Object> unknownCartAdd = event(BehaviorEventType.CART_ADD);
		unknownCartAdd.put("productId", UUID.randomUUID().toString());

		MvcResult result = send(this.consumerId, unknownCartAdd, valid, unknownView).andReturn();

		assertError(result, 400, ErrorCode.INVALID_EVENT);
		assertThat(detailKeys(result)).containsExactly(BehaviorEventRecorder.EVENT_IDS_DETAIL);
		assertThat(ids(result, "$.error.details." + BehaviorEventRecorder.EVENT_IDS_DETAIL))
			.containsExactly(idOf(unknownCartAdd), idOf(unknownView));
		assertThat(countRows(idOf(valid))).isZero();
	}

	@Test
	@DisplayName("형식 오류와 없는 상품이 섞인 묶음은 형식 오류만 보고한다(상품 확인은 형식 검사를 통과한 뒤에 한다)")
	void reportsFormatErrorsBeforeUnknownProducts() throws Exception {
		Map<String, Object> unknownProduct = view();
		unknownProduct.put("productId", UUID.randomUUID().toString());
		Map<String, Object> badPrice = view();
		badPrice.put("presentedPrice", 0);

		MvcResult result = send(this.consumerId, unknownProduct, badPrice).andReturn();

		assertError(result, 400, ErrorCode.INVALID_EVENT);
		assertThat(detailKeys(result)).containsExactly(BehaviorEventRecorder.EVENT_IDS_DETAIL);
		assertThat(ids(result, "$.error.details." + BehaviorEventRecorder.EVENT_IDS_DETAIL))
			.containsExactly(idOf(badPrice));
	}

	@Test
	@DisplayName("서로 다른 상품 id가 바인드 변수 한도(65,535개)보다 많아도 한 번에 확인해 400 INVALID_EVENT로 응답한다")
	void checksProductsBeyondBindParameterLimit() throws Exception {
		int count = 70_000;
		List<Map<String, Object>> events = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			Map<String, Object> event = view();
			event.put("productId", UUID.randomUUID().toString());
			events.add(event);
		}

		MvcResult result = this.mvc.perform(as(request(events), this.consumerId, AccountRole.CONSUMER)).andReturn();

		assertError(result, 400, ErrorCode.INVALID_EVENT);
		assertThat(ids(result, "$.error.details." + BehaviorEventRecorder.EVENT_IDS_DETAIL)).hasSize(count)
			.startsWith(idOf(events.get(0)))
			.endsWith(idOf(events.get(count - 1)));
	}

	@Test
	@DisplayName("ROC-131: 내린(hidden) 상품을 가리키는 이벤트는 없는 상품과 같이 400 INVALID_EVENT(요청 순서)이고 묶음 전체를 저장하지 않는다")
	void rejectsHiddenProduct() throws Exception {
		int hiddenCategoryId = insertCategory();
		UUID hiddenProductId = insertProduct(hiddenCategoryId);
		this.jdbc.update("update product set status = 'hidden', \"hiddenAt\" = now() where id = ?", hiddenProductId);
		Map<String, Object> valid = view();
		Map<String, Object> hiddenView = view();
		hiddenView.put("productId", hiddenProductId.toString());
		Map<String, Object> unknownView = view();
		unknownView.put("productId", UUID.randomUUID().toString());

		MvcResult result = send(this.consumerId, unknownView, valid, hiddenView).andReturn();

		assertError(result, 400, ErrorCode.INVALID_EVENT);
		assertThat(detailKeys(result)).containsExactly(BehaviorEventRecorder.EVENT_IDS_DETAIL);
		assertThat(ids(result, "$.error.details." + BehaviorEventRecorder.EVENT_IDS_DETAIL))
			.containsExactly(idOf(unknownView), idOf(hiddenView));
		assertThat(countRows(idOf(valid))).isZero();
		assertThat(countRows(idOf(hiddenView))).isZero();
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

	private Map<String, Object> impressionOf(UUID productId, int presentedPrice) {
		Map<String, Object> event = event(BehaviorEventType.IMPRESSION);
		event.put("productId", productId.toString());
		event.put("presentedPrice", presentedPrice);
		return event;
	}

	/**
	 * 값이 모두 맞는 가상 구매 이벤트(본인 가상 주문). POST /events는 이것도 거절한다(ADR-028).
	 */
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
