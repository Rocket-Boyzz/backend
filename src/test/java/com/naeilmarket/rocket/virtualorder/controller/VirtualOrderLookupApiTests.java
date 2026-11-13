package com.naeilmarket.rocket.virtualorder.controller;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.common.web.RequestIdFilter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * ROC-128: 본인 가상 주문 목록·상세 조회(API 명세서 §8, FR-049, NFR-006)와 주문 항목 순서(position)를 PostgreSQL 17
 * (Testcontainers)까지 거쳐 확인한다.
 *
 * <p>
 * 검사 순서(ADR 2026-11-02-virtual-order-lookup): 역할(경로 규칙 403 {@code CONSUMER_ONLY}) → 소비자 상태(401·403
 * {@code ACCOUNT_WITHDRAWN}) → 형식 틀린 id·쿼리(400 {@code INVALID_INPUT}) → 없는 주문(404 {@code ORDER_NOT_FOUND}) → 남의
 * 주문(403 {@code FORBIDDEN_ORDER}).
 *
 * <p>
 * 소비자·카테고리·상품·주문은 테스트마다 새로 넣고, 결과는 그 테스트의 소비자로 좁혀 확인한다. 정렬·커서 테스트의 주문은 시각을
 * 정해 DB에 직접 넣는다(API로 넣으면 시각을 고를 수 없다).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class VirtualOrderLookupApiTests {

	private static final String VIRTUAL_ORDERS = "/api/v1/virtual-orders";

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	// ===== 상세 =====

	@Test
	@DisplayName("ROC-128: 본인 주문 상세는 200이고 POST 응답과 같은 모양·같은 값이다")
	void detailIsSameAsPlacedResponse() throws Exception {
		UUID consumerId = insertConsumer("active");
		int categoryId = insertCategory();
		UUID noodle = insertProduct(categoryId, "불맛 마라 비빔면", 4_500, "listed");
		UUID dumpling = insertProduct(categoryId, "새우 물만두", 6_900, "listed");
		String placed = placeOrder(consumerId, """
				{"purchasePath":"cart","items":[{"productId":"%s","quantity":2},{"productId":"%s","quantity":1}],
				 "payLabel":"내일페이"}""".formatted(noodle, dumpling));
		String orderId = JsonPath.read(placed, "$.id");

		MvcResult result = detail(consumerId, orderId);

		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(200);
		String json = body(result);
		assertThat(json).isEqualTo(placed);
		assertThat(JsonPath.<Map<String, Object>>read(json, "$")).containsOnlyKeys("id", "orderNo", "purchasePath",
				"totalAmount", "payLabel", "items", "createdAt");
		assertThat(JsonPath.<Map<String, Object>>read(json, "$.items[0]")).containsOnlyKeys("productId",
				"productName", "presentedPrice", "quantity", "imageUrl", "productStatus", "productType", "priceRating");
		assertThat((String) JsonPath.read(json, "$.id")).isEqualTo(orderId);
		assertThat((String) JsonPath.read(json, "$.purchasePath")).isEqualTo("cart");
		assertThat((Integer) JsonPath.read(json, "$.totalAmount")).isEqualTo(4_500 * 2 + 6_900);
		assertThat((String) JsonPath.read(json, "$.payLabel")).isEqualTo("내일페이");
		assertThat(JsonPath.<List<String>>read(json, "$.items[*].productId")).containsExactly(noodle.toString(),
				dumpling.toString());
		assertThat(JsonPath.<List<String>>read(json, "$.items[*].productName")).containsExactly("불맛 마라 비빔면",
				"새우 물만두");
		assertThat(JsonPath.<List<Integer>>read(json, "$.items[*].presentedPrice")).containsExactly(4_500, 6_900);
		assertThat(JsonPath.<List<Integer>>read(json, "$.items[*].quantity")).containsExactly(2, 1);
	}

	@Test
	@DisplayName("ROC-128: 주문 ID를 대문자로 보내도 같은 주문이다")
	void detailAcceptsUppercaseId() throws Exception {
		UUID consumerId = insertConsumer("active");
		String placed = placeOrder(consumerId, directOrder(insertProduct(insertCategory(), "보리차", 1_200, "listed")));
		String orderId = JsonPath.read(placed, "$.id");

		MvcResult result = detail(consumerId, orderId.toUpperCase(Locale.ROOT));

		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(200);
		assertThat(body(result)).isEqualTo(placed);
	}

	@Test
	@DisplayName("ROC-128: 없는 주문은 404 ORDER_NOT_FOUND이다")
	void unknownOrderIsNotFound() throws Exception {
		UUID consumerId = insertConsumer("active");

		assertError(detail(consumerId, UUID.randomUUID().toString()), 404, "ORDER_NOT_FOUND");
	}

	@Test
	@DisplayName("ROC-128: 다른 소비자의 주문은 403 FORBIDDEN_ORDER이고 본문에 주문 ID·주문번호·상품·가격·수량이 없다(NFR-006)")
	void otherConsumersOrderIsForbidden() throws Exception {
		UUID owner = insertConsumer("active");
		UUID other = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "비밀 한정 상품", 7_777, "listed");
		String placed = placeOrder(owner, """
				{"purchasePath":"direct","items":[{"productId":"%s","quantity":3}],"payLabel":"비밀페이"}"""
			.formatted(productId));
		String orderId = JsonPath.read(placed, "$.id");

		MvcResult result = detail(other, orderId);

		assertError(result, 403, "FORBIDDEN_ORDER");
		String json = body(result);
		assertThat(JsonPath.<Map<String, Object>>read(json, "$.error.details")).isEmpty();
		assertThat(json).doesNotContain(orderId, (String) JsonPath.read(placed, "$.orderNo"), productId.toString(),
				"비밀 한정 상품", "비밀페이", "items", "quantity");
		// 가격·수량 숫자는 requestId(임의 16진수)에 우연히 들어갈 수 있어 문자열로 찾지 않는다. 자유 문자열은 message와
		// requestId뿐이고(assertError) details는 비어 있다.
		assertThat((String) JsonPath.read(json, "$.error.message")).isEqualTo("다른 소비자의 주문에는 접근할 수 없습니다.");
	}

	@ParameterizedTest
	@ValueSource(strings = { "not-a-uuid", "1-1-1-1-1", "123", "00000000-0000-0000-0000-00000000000g" })
	@DisplayName("ROC-128: 형식이 틀린 주문 ID는 400 INVALID_INPUT(fields: virtualOrderId)이다")
	void malformedIdIsInvalidInput(String id) throws Exception {
		UUID consumerId = insertConsumer("active");

		MvcResult result = detail(consumerId, id);

		assertError(result, 400, "INVALID_INPUT");
		assertThat(JsonPath.<List<String>>read(body(result), "$.error.details.fields[*].field"))
			.containsExactly("virtualOrderId");
	}

	@ParameterizedTest
	@EnumSource(value = AccountRole.class, names = { "COMPANY", "OPERATOR" })
	@DisplayName("ROC-128: 기업·운영자 토큰이면 상세·목록 모두 403 CONSUMER_ONLY이다")
	void companyAndOperatorAreConsumerOnly(AccountRole role) throws Exception {
		UUID owner = insertConsumer("active");
		String orderId = JsonPath.read(
				placeOrder(owner, directOrder(insertProduct(insertCategory(), "보리차", 1_200, "listed"))), "$.id");
		UUID accountId = UUID.randomUUID();

		assertError(this.mvc.perform(as(get(VIRTUAL_ORDERS + "/" + orderId), accountId, role)).andReturn(), 403,
				"CONSUMER_ONLY");
		assertError(this.mvc.perform(as(get(VIRTUAL_ORDERS), accountId, role)).andReturn(), 403, "CONSUMER_ONLY");
	}

	@Test
	@DisplayName("ROC-128: 토큰 없이 부르면 상세·목록 모두 401 UNAUTHORIZED이다")
	void anonymousIsUnauthorized() throws Exception {
		assertError(this.mvc.perform(get(VIRTUAL_ORDERS + "/" + UUID.randomUUID())).andReturn(), 401,
				"UNAUTHORIZED");
		assertError(this.mvc.perform(get(VIRTUAL_ORDERS)).andReturn(), 401, "UNAUTHORIZED");
	}

	@Test
	@DisplayName("ROC-128: 탈퇴한 소비자의 유효한 토큰이면 본인 주문이어도 상세·목록 모두 403 ACCOUNT_WITHDRAWN이다")
	void withdrawnConsumerIsRejected() throws Exception {
		UUID consumerId = insertConsumer("active");
		String orderId = JsonPath.read(
				placeOrder(consumerId, directOrder(insertProduct(insertCategory(), "보리차", 1_200, "listed"))), "$.id");
		this.jdbc.update("update consumer set status = 'withdrawn' where id = ?", consumerId);

		assertError(detail(consumerId, orderId), 403, "ACCOUNT_WITHDRAWN");
		assertError(list(consumerId, Map.of()), 403, "ACCOUNT_WITHDRAWN");
	}

	@Test
	@DisplayName("ROC-128: 검사 순서 — 탈퇴한 소비자는 형식 틀린 id·없는 주문·틀린 size보다 403 ACCOUNT_WITHDRAWN이 먼저다")
	void withdrawnBeforeInputAndNotFound() throws Exception {
		UUID consumerId = insertConsumer("withdrawn");

		assertError(detail(consumerId, "not-a-uuid"), 403, "ACCOUNT_WITHDRAWN");
		assertError(detail(consumerId, UUID.randomUUID().toString()), 403, "ACCOUNT_WITHDRAWN");
		assertError(list(consumerId, Map.of("size", "0")), 403, "ACCOUNT_WITHDRAWN");
	}

	@Test
	@DisplayName("ROC-128: 토큰의 소비자 계정이 없으면 상세·목록 모두 401 UNAUTHORIZED이다(주문 생성과 같은 처리)")
	void unknownConsumerIsUnauthorized() throws Exception {
		UUID consumerId = UUID.randomUUID();

		assertError(detail(consumerId, UUID.randomUUID().toString()), 401, "UNAUTHORIZED");
		assertError(list(consumerId, Map.of()), 401, "UNAUTHORIZED");
	}

	// ===== 목록 =====

	@Test
	@DisplayName("ROC-128: 목록에는 본인 주문만 있고 항목은 POST 응답과 같은 모양이다")
	void listsOnlyOwnOrders() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID other = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		String first = placeOrder(consumerId, directOrder(productId));
		String second = placeOrder(consumerId, directOrder(productId));
		placeOrder(other, directOrder(productId));

		MvcResult result = list(consumerId, Map.of());

		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(200);
		String json = body(result);
		assertThat(JsonPath.<Map<String, Object>>read(json, "$")).containsOnlyKeys("items", "nextCursor");
		assertThat((Object) JsonPath.read(json, "$.nextCursor")).isNull();
		// 같은 소비자의 두 주문은 나중 것이 먼저다(createdAt 내림차순).
		assertThat(JsonPath.<List<Map<String, Object>>>read(json, "$.items"))
			.containsExactly(JsonPath.read(second, "$"), JsonPath.read(first, "$"));
	}

	@Test
	@DisplayName("ROC-128: 주문이 없으면 200 { items: [], nextCursor: null }이다")
	void emptyList() throws Exception {
		UUID consumerId = insertConsumer("active");

		MvcResult result = list(consumerId, Map.of());

		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(200);
		assertThat(JsonPath.<List<Object>>read(body(result), "$.items")).isEmpty();
		assertThat((Object) JsonPath.read(body(result), "$.nextCursor")).isNull();
	}

	@Test
	@DisplayName("ROC-128: 목록은 createdAt 내림차순, 같은 시각이면 id 내림차순이다")
	void listOrder() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		Instant base = Instant.now().truncatedTo(ChronoUnit.MICROS);
		List<UUID> expected = expectedOrder(List.of(insertOrder(consumerId, productId, base.minusSeconds(60)),
				insertOrder(consumerId, productId, base), insertOrder(consumerId, productId, base),
				insertOrder(consumerId, productId, base), insertOrder(consumerId, productId, base.minusSeconds(30))));

		MvcResult result = list(consumerId, Map.of());

		assertThat(JsonPath.<List<String>>read(body(result), "$.items[*].id"))
			.containsExactlyElementsOf(expected.stream().map(UUID::toString).toList());
	}

	@Test
	@DisplayName("ROC-128: nextCursor를 따라가면 같은 시각의 주문이 페이지 경계에 걸려도 중복·누락 없이 정렬 순서대로 모두 읽는다")
	void cursorPagingHasNoDuplicatesOrGaps() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		Instant base = Instant.now().truncatedTo(ChronoUnit.MICROS);
		List<UUID> inserted = new ArrayList<>();
		for (int i = 0; i < 7; i++) {
			// 0·1·2는 같은 시각(페이지 크기 2의 경계에 걸침), 나머지는 1초씩 다르다.
			inserted.add(insertOrder(consumerId, productId, (i < 3) ? base : base.minusSeconds(i)));
		}
		List<String> expected = expectedOrder(inserted).stream().map(UUID::toString).toList();

		List<String> read = new ArrayList<>();
		List<Integer> pageSizes = new ArrayList<>();
		String cursor = null;
		do {
			MvcResult page = list(consumerId, (cursor == null) ? Map.of("size", "2") : Map.of("size", "2", "cursor",
					cursor));
			assertThat(page.getResponse().getStatus()).as(body(page)).isEqualTo(200);
			List<String> ids = JsonPath.read(body(page), "$.items[*].id");
			pageSizes.add(ids.size());
			read.addAll(ids);
			cursor = JsonPath.read(body(page), "$.nextCursor");
		}
		while (cursor != null);

		assertThat(read).containsExactlyElementsOf(expected);
		assertThat(new HashSet<>(read)).hasSize(7);
		assertThat(pageSizes).containsExactly(2, 2, 2, 1);
	}

	@Test
	@DisplayName("ROC-128: 마지막 페이지가 꽉 차도 다음 주문이 없으면 nextCursor는 null이다")
	void exactPageHasNoNextCursor() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		Instant base = Instant.now().truncatedTo(ChronoUnit.MICROS);
		for (int i = 0; i < 3; i++) {
			insertOrder(consumerId, productId, base.minusSeconds(i));
		}

		MvcResult result = list(consumerId, Map.of("size", "3"));

		assertThat(JsonPath.<List<String>>read(body(result), "$.items[*].id")).hasSize(3);
		assertThat((Object) JsonPath.read(body(result), "$.nextCursor")).isNull();
	}

	@Test
	@DisplayName("ROC-128: size를 빼거나 비우면 20개씩, size는 1과 100을 받는다")
	void sizeDefaultAndBounds() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		Instant base = Instant.now().truncatedTo(ChronoUnit.MICROS);
		for (int i = 0; i < 21; i++) {
			insertOrder(consumerId, productId, base.minusSeconds(i));
		}

		assertPage(list(consumerId, Map.of()), 20, true);
		assertPage(list(consumerId, Map.of("size", "")), 20, true);
		assertPage(list(consumerId, Map.of("size", "1")), 1, true);
		assertPage(list(consumerId, Map.of("size", "100")), 21, false);
	}

	@ParameterizedTest
	@ValueSource(strings = { "0", "101", "-1", "abc", "1.5", "99999999999" })
	@DisplayName("ROC-128: size가 1~100 정수가 아니면 400 INVALID_INPUT(fields: size)이다")
	void invalidSize(String size) throws Exception {
		UUID consumerId = insertConsumer("active");

		MvcResult result = list(consumerId, Map.of("size", size));

		assertError(result, 400, "INVALID_INPUT");
		assertThat(JsonPath.<List<String>>read(body(result), "$.error.details.fields[*].field"))
			.containsExactly("size");
	}

	@Test
	@DisplayName("ROC-128: 해석할 수 없는 cursor는 400 INVALID_INPUT이고, size도 틀리면 두 항목을 모두 details.fields에 담는다")
	void invalidCursorAndSizeAreCollected() throws Exception {
		UUID consumerId = insertConsumer("active");

		MvcResult cursorOnly = list(consumerId, Map.of("cursor", "!!!"));
		assertError(cursorOnly, 400, "INVALID_INPUT");
		assertThat(JsonPath.<List<String>>read(body(cursorOnly), "$.error.details.fields[*].field"))
			.containsExactly("cursor");

		MvcResult both = list(consumerId, Map.of("cursor", "bm90LWpzb24", "size", "0"));
		assertError(both, 400, "INVALID_INPUT");
		assertThat(JsonPath.<List<String>>read(body(both), "$.error.details.fields[*].field"))
			.containsExactlyInAnyOrder("cursor", "size");
	}

	// ===== 스냅샷 유지 =====

	@Test
	@DisplayName("ROC-128: 주문 뒤 상품 이름·가격을 바꾸고 내려도(hidden) 상세·목록은 주문 당시 상품명·가격·수량 그대로다(productStatus만 hidden, ROC-309)")
	void snapshotSurvivesProductChanges() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		String placed = placeOrder(consumerId, """
				{"purchasePath":"direct","items":[{"productId":"%s","quantity":4}]}""".formatted(productId));
		String orderId = JsonPath.read(placed, "$.id");

		this.jdbc.update(
				"update product set name = '보리차 리뉴얼', price = 9900, status = 'hidden', \"hiddenAt\" = now() where id = ?",
				productId);

		// 진열 상태(productStatus, ROC-309)만 지금 상품 값을 따른다.
		String expected = placed.replace("\"productStatus\":\"listed\"", "\"productStatus\":\"hidden\"");
		MvcResult detail = detail(consumerId, orderId);
		assertThat(body(detail)).isEqualTo(expected);
		assertThat((String) JsonPath.read(body(detail), "$.items[0].productName")).isEqualTo("보리차");
		assertThat((Integer) JsonPath.read(body(detail), "$.items[0].presentedPrice")).isEqualTo(1_200);
		assertThat((Integer) JsonPath.read(body(detail), "$.items[0].quantity")).isEqualTo(4);
		assertThat((Integer) JsonPath.read(body(detail), "$.totalAmount")).isEqualTo(4_800);
		Map<String, Object> placedOrder = JsonPath.read(expected, "$");
		assertThat(JsonPath.<List<Map<String, Object>>>read(body(list(consumerId, Map.of())), "$.items"))
			.containsExactly(placedOrder);
	}

	// ===== 항목 순서 (position) =====

	@Test
	@DisplayName("ROC-128: 요청 순서 B·A·C로 주문하면 position 0·1·2로 저장하고 POST 응답·같은 키 재생·상세·목록 모두 B·A·C다")
	void itemsFollowRequestOrder() throws Exception {
		UUID consumerId = insertConsumer("active");
		int categoryId = insertCategory();
		// 이름순(가·나·다)과 요청 순서(나·가·다)가 다르게 둔다.
		UUID a = insertProduct(categoryId, "가 상품", 1_000, "listed");
		UUID b = insertProduct(categoryId, "나 상품", 2_000, "listed");
		UUID c = insertProduct(categoryId, "다 상품", 3_000, "listed");
		List<String> expected = List.of(b.toString(), a.toString(), c.toString());
		String body = """
				{"purchasePath":"cart","items":[{"productId":"%s","quantity":1},{"productId":"%s","quantity":2},
				 {"productId":"%s","quantity":3}]}""".formatted(b, a, c);
		String key = "order-" + UUID.randomUUID();

		MvcResult first = this.mvc.perform(orderRequest(consumerId, key, body)).andReturn();
		MvcResult replay = this.mvc.perform(orderRequest(consumerId, key, body)).andReturn();
		assertThat(first.getResponse().getStatus()).as(body(first)).isEqualTo(201);
		assertThat(replay.getResponse().getStatus()).as(body(replay)).isEqualTo(201);
		String orderId = JsonPath.read(body(first), "$.id");

		assertThat(JsonPath.<List<String>>read(body(first), "$.items[*].productId")).containsExactlyElementsOf(expected);
		assertThat(JsonPath.<List<String>>read(body(replay), "$.items[*].productId"))
			.containsExactlyElementsOf(expected);
		assertThat(JsonPath.<List<String>>read(body(detail(consumerId, orderId)), "$.items[*].productId"))
			.containsExactlyElementsOf(expected);
		assertThat(JsonPath.<List<String>>read(body(list(consumerId, Map.of())), "$.items[0].items[*].productId"))
			.containsExactlyElementsOf(expected);
		assertThat(this.jdbc.queryForList("""
				select "productId" from "virtualOrderItem" where "virtualOrderId" = ? order by "position"
				""",
				UUID.class, UUID.fromString(orderId)))
			.containsExactly(b, a, c);
		assertThat(this.jdbc.queryForList("""
				select "position" from "virtualOrderItem" where "virtualOrderId" = ? order by "position"
				""",
				Integer.class, UUID.fromString(orderId)))
			.containsExactly(0, 1, 2);
	}

	// ===== 도우미 =====

	/** 공통 오류 형식 { "error": { code, message, requestId, details } }. */
	private static void assertError(MvcResult result, int status, String code) throws Exception {
		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(status);
		assertThat(result.getResponse().getContentType()).startsWith("application/json");
		String body = body(result);
		assertThat(JsonPath.<Map<String, Object>>read(body, "$")).containsOnlyKeys("error");
		assertThat(JsonPath.<Map<String, Object>>read(body, "$.error")).containsOnlyKeys("code", "message",
				"requestId", "details");
		assertThat((String) JsonPath.read(body, "$.error.code")).isEqualTo(code);
		assertThat((String) JsonPath.read(body, "$.error.message")).isNotBlank();
		assertThat((String) JsonPath.read(body, "$.error.requestId"))
			.isEqualTo(result.getResponse().getHeader(RequestIdFilter.HEADER))
			.startsWith("req_");
	}

	private static void assertPage(MvcResult result, int size, boolean hasNext) throws Exception {
		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(200);
		assertThat(JsonPath.<List<Object>>read(body(result), "$.items")).hasSize(size);
		Object nextCursor = JsonPath.read(body(result), "$.nextCursor");
		if (hasNext) {
			assertThat(nextCursor).isInstanceOf(String.class);
		}
		else {
			assertThat(nextCursor).isNull();
		}
	}

	/** 넣은 주문을 DB의 (createdAt desc, id desc) 순서로 늘어놓는다. 기대값을 구현과 따로 DB에 물어 만든다. */
	private List<UUID> expectedOrder(List<UUID> orderIds) {
		return this.jdbc.queryForList("""
				select id from "virtualOrder" where id = any(?) order by "createdAt" desc, id desc""", UUID.class,
				(Object) orderIds.toArray(UUID[]::new));
	}

	private MvcResult detail(UUID consumerId, String orderId) throws Exception {
		return this.mvc.perform(as(get(VIRTUAL_ORDERS + "/" + orderId), consumerId, AccountRole.CONSUMER)).andReturn();
	}

	private MvcResult list(UUID consumerId, Map<String, String> params) throws Exception {
		MockHttpServletRequestBuilder request = as(get(VIRTUAL_ORDERS), consumerId, AccountRole.CONSUMER);
		params.forEach(request::param);
		return this.mvc.perform(request).andReturn();
	}

	/** 새 Idempotency-Key로 주문하고 201 응답 본문을 돌려준다. */
	private String placeOrder(UUID consumerId, String body) throws Exception {
		MvcResult result = this.mvc.perform(orderRequest(consumerId, "order-" + UUID.randomUUID(), body)).andReturn();
		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(201);
		return body(result);
	}

	private MockHttpServletRequestBuilder orderRequest(UUID consumerId, String key, String body) {
		return as(post(VIRTUAL_ORDERS), consumerId, AccountRole.CONSUMER).header(IdempotencyService.HEADER, key)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body);
	}

	private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, UUID accountId, AccountRole role) {
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.tokens.issueAccessToken(accountId, role));
	}

	private static String directOrder(UUID productId) {
		return """
				{"purchasePath":"direct","items":[{"productId":"%s","quantity":1}],"payLabel":"내일페이"}"""
			.formatted(productId);
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	/**
	 * 정렬·커서 확인용 주문을 시각을 정해 DB에 직접 넣는다(항목 1개, position 0). orderNo는 주문번호 생성기가 읽는
	 * {@code yyyyMMdd-NNNNNN} 범위에 들지 않는 값을 쓴다.
	 */
	private UUID insertOrder(UUID consumerId, UUID productId, Instant createdAt) {
		UUID orderId = this.jdbc.queryForObject("""
				insert into "virtualOrder" ("orderNo", "consumerId", "purchasePath", "totalAmount", "payLabel", "createdAt")
				values (?, ?, 'direct', 1200, null, ?) returning id""", UUID.class, "test-" + UUID.randomUUID(),
				consumerId, OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC));
		this.jdbc.update("""
				insert into "virtualOrderItem" ("virtualOrderId", "productId", quantity, "presentedPrice", "productName",
				  "position")
				values (?, ?, 1, 1200, '보리차', 0)""", orderId, productId);
		return orderId;
	}

	private UUID insertConsumer(String status) {
		return this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender, status) values (?, '20대', '여', ?) returning id""",
				UUID.class, "소비자-" + UUID.randomUUID(), status);
	}

	/** 대분류(depth 1) 카테고리를 새로 넣는다. */
	private int insertCategory() {
		return this.jdbc.queryForObject("insert into category (depth, name, \"naverCategoryCode\") values (1, ?, 'T-' || gen_random_uuid()) returning id",
				Integer.class, "카테고리-" + UUID.randomUUID());
	}

	/** 기존 상품(existing, 기업 없음) 한 행을 넣는다. */
	private UUID insertProduct(int categoryId, String name, int price, String status) {
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1) returning id""", UUID.class,
				"test/" + UUID.randomUUID() + ".png");
		return this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", name, price, "unitLabel", description,
				  "mainProductImageId", status)
				values ('existing', ?, ?, ?, '1개', '상품 설명', ?, ?) returning id""", UUID.class, categoryId, name,
				price, imageId, status);
	}

}
