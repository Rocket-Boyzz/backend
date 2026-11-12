package com.naeilmarket.rocket.virtualorder.controller;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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

import tools.jackson.databind.node.IntNode;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.common.web.RequestIdFilter;
import com.naeilmarket.rocket.virtualorder.dto.VirtualOrderRequest;
import com.naeilmarket.rocket.virtualorder.service.VirtualOrderService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 가상 주문 저장 API(API 명세서 §8, POST /api/v1/virtual-orders)를 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 *
 * <p>
 * 소비자·카테고리·이미지·상품은 테스트마다 새로 넣는다. 저장 결과는 그 테스트의 소비자 ID나 주문 ID로 좁혀 확인한다.
 *
 * <p>
 * {@code Idempotency-Key}는 필수다(ROC-126). {@link #order(UUID, String)}는 요청마다 새 키를 붙이고, 같은 키를 다시 쓰는
 * 테스트는 {@link #order(UUID, String, String)}로 키를 정한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class VirtualOrderApiTests {

	private static final String VIRTUAL_ORDERS = "/api/v1/virtual-orders";

	private static final ZoneId KST = ZoneId.of("Asia/Seoul");

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private VirtualOrderService service;

	// ===== 저장 =====

	@Test
	@DisplayName("소비자가 진열 중 상품으로 주문하면 201과 주문·항목을 돌려주고 합계는 서버 가격 × 수량이다")
	void placesOrder() throws Exception {
		UUID consumerId = insertConsumer("active");
		int categoryId = insertCategory();
		UUID noodle = insertProduct(categoryId, "불맛 마라 비빔면", 4_500, "listed");
		UUID dumpling = insertProduct(categoryId, "새우 물만두", 6_900, "listed");
		String body = """
				{"purchasePath":"cart","items":[{"productId":"%s","quantity":2},{"productId":"%s","quantity":1}],
				 "payLabel":"내일페이"}""".formatted(noodle, dumpling);

		MvcResult result = order(consumerId, body).andExpect(status().isCreated())
			.andExpect(jsonPath("$.length()").value(7))
			.andExpect(jsonPath("$.id").isString())
			.andExpect(jsonPath("$.orderNo").isString())
			.andExpect(jsonPath("$.purchasePath").value("cart"))
			.andExpect(jsonPath("$.totalAmount").value(4_500 * 2 + 6_900))
			.andExpect(jsonPath("$.payLabel").value("내일페이"))
			.andExpect(jsonPath("$.items.length()").value(2))
			.andExpect(jsonPath("$.items[0].length()").value(8))
			.andExpect(jsonPath("$.items[0].productId").value(noodle.toString()))
			.andExpect(jsonPath("$.items[0].productName").value("불맛 마라 비빔면"))
			.andExpect(jsonPath("$.items[0].presentedPrice").value(4_500))
			.andExpect(jsonPath("$.items[0].quantity").value(2))
			// ROC-314: 상품 종류, 평가 전 가격 평가는 키가 있고 null
			.andExpect(jsonPath("$.items[0].productType").value("existing"))
			.andExpect(jsonPath("$.items[0].priceRating").value(org.hamcrest.Matchers.nullValue()))
			.andExpect(jsonPath("$.items[1].productId").value(dumpling.toString()))
			.andExpect(jsonPath("$.items[1].productName").value("새우 물만두"))
			.andExpect(jsonPath("$.items[1].presentedPrice").value(6_900))
			.andExpect(jsonPath("$.items[1].quantity").value(1))
			.andReturn();

		UUID orderId = UUID.fromString(JsonPath.read(body(result), "$.id"));
		Map<String, Object> saved = this.jdbc.queryForMap("""
				select "orderNo", "consumerId", "purchasePath", "totalAmount", "payLabel", "createdAt"
				from "virtualOrder" where id = ?""", orderId);
		assertThat(saved).containsEntry("orderNo", JsonPath.read(body(result), "$.orderNo"))
			.containsEntry("consumerId", consumerId)
			.containsEntry("purchasePath", "cart")
			.containsEntry("totalAmount", 15_900L)
			.containsEntry("payLabel", "내일페이");
		assertThat(((Timestamp) saved.get("createdAt")).toInstant())
			.isEqualTo(Instant.parse(JsonPath.read(body(result), "$.createdAt")));
		List<Map<String, Object>> items = this.jdbc.queryForList("""
				select "productId", quantity, "presentedPrice", "productName"
				from "virtualOrderItem" where "virtualOrderId" = ? order by "presentedPrice" asc""", orderId);
		assertThat(items).containsExactly(
				Map.of("productId", noodle, "quantity", 2, "presentedPrice", 4_500, "productName", "불맛 마라 비빔면"),
				Map.of("productId", dumpling, "quantity", 1, "presentedPrice", 6_900, "productName", "새우 물만두"));
	}

	@Test
	@DisplayName("ROC-112 개선: 합계가 int 최대를 넘어도 201이고 응답과 DB의 totalAmount는 정확한 long 값이다")
	void totalAmountBeyondIntRange() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "고가 한정판", 2_000_000_000, "listed");
		long expected = 4_000_000_000L;

		MvcResult result = order(consumerId, directOrder(productId, 2)).andExpect(status().isCreated())
			.andExpect(jsonPath("$.totalAmount").value(expected))
			.andExpect(jsonPath("$.items[0].presentedPrice").value(2_000_000_000))
			.andReturn();

		UUID orderId = UUID.fromString(JsonPath.read(body(result), "$.id"));
		assertThat(this.jdbc.queryForObject("select \"totalAmount\" from \"virtualOrder\" where id = ?", Long.class,
				orderId))
			.isEqualTo(expected);
	}

	@Test
	@DisplayName("createdAt은 ISO 8601 UTC 문자열이고 orderNo는 그 시각의 한국 날짜 yyyyMMdd-6자리 순번이다")
	void orderNoAndCreatedAtFormat() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		Instant before = Instant.now();

		MvcResult result = order(consumerId, directOrder(productId, 1)).andExpect(status().isCreated()).andReturn();

		String createdAtText = JsonPath.read(body(result), "$.createdAt");
		assertThat(createdAtText).endsWith("Z");
		Instant createdAt = Instant.parse(createdAtText);
		assertThat(createdAt).isBetween(before.minusSeconds(1), Instant.now());
		String orderNo = JsonPath.read(body(result), "$.orderNo");
		assertThat(orderNo).matches("\\d{8}-\\d{6}")
			.startsWith(kstDate(createdAt) + "-")
			.doesNotEndWith("-000000");
	}

	@Test
	@DisplayName("동시에 들어온 주문도 모두 저장되고 orderNo가 겹치지 않는다")
	void concurrentOrdersGetDistinctOrderNo() throws Exception {
		int orderCount = 8;
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		List<UUID> consumerIds = new ArrayList<>();
		for (int i = 0; i < orderCount; i++) {
			consumerIds.add(insertConsumer("active"));
		}
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(orderCount);
		try {
			List<Future<MvcResult>> futures = new ArrayList<>();
			for (UUID consumerId : consumerIds) {
				futures.add(executor.submit(() -> {
					start.await();
					return order(consumerId, directOrder(productId, 1)).andReturn();
				}));
			}
			start.countDown();

			Set<String> orderNos = new HashSet<>();
			for (Future<MvcResult> future : futures) {
				MvcResult result = future.get(30, TimeUnit.SECONDS);
				assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(201);
				orderNos.add(JsonPath.read(body(result), "$.orderNo"));
			}
			assertThat(orderNos).hasSize(orderCount);
		}
		finally {
			executor.shutdownNow();
		}
	}

	@Test
	@DisplayName("payLabel을 보내지 않으면 NULL로 저장하고 응답에 null로 준다")
	void payLabelIsOptional() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");

		MvcResult result = order(consumerId, """
				{"purchasePath":"direct","items":[{"productId":"%s","quantity":3}]}""".formatted(productId))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.purchasePath").value("direct"))
			.andExpect(jsonPath("$.totalAmount").value(3_600))
			.andExpect(jsonPath("$.payLabel").isEmpty())
			.andReturn();

		assertThat(body(result)).contains("\"payLabel\":null");
		UUID orderId = UUID.fromString(JsonPath.read(body(result), "$.id"));
		assertThat(this.jdbc.queryForObject("select \"payLabel\" from \"virtualOrder\" where id = ?", String.class,
				orderId))
			.isNull();
	}

	@Test
	@DisplayName("클라이언트가 가격·합계·상품명·consumerId를 보내도 무시하고 서버 값과 토큰의 계정으로 저장한다")
	void ignoresClientPricesAndIds() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID otherConsumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		String body = """
				{"purchasePath":"direct","consumerId":"%s","totalAmount":1,"price":1,
				 "items":[{"productId":"%s","quantity":2,"presentedPrice":1,"price":1,"productName":"가짜"}]}"""
			.formatted(otherConsumerId, productId);

		MvcResult result = order(consumerId, body).andExpect(status().isCreated())
			.andExpect(jsonPath("$.totalAmount").value(2_400))
			.andExpect(jsonPath("$.items[0].presentedPrice").value(1_200))
			.andExpect(jsonPath("$.items[0].productName").value("보리차"))
			.andReturn();

		UUID orderId = UUID.fromString(JsonPath.read(body(result), "$.id"));
		assertThat(this.jdbc.queryForObject("select \"consumerId\" from \"virtualOrder\" where id = ?", UUID.class,
				orderId))
			.isEqualTo(consumerId);
		assertThat(this.jdbc.queryForObject("""
				select "presentedPrice" from "virtualOrderItem" where "virtualOrderId" = ?""", Integer.class, orderId))
			.isEqualTo(1_200);
		assertThat(countOrders(otherConsumerId)).isZero();
	}

	@Test
	@DisplayName("주문 뒤 상품 가격·이름이 바뀌어도 저장된 주문 항목의 상품명·가격·합계는 그대로다")
	void keepsSnapshotAfterProductChanges() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		MvcResult result = order(consumerId, directOrder(productId, 2)).andExpect(status().isCreated()).andReturn();
		UUID orderId = UUID.fromString(JsonPath.read(body(result), "$.id"));

		this.jdbc.update("update product set name = '보리차 리뉴얼', price = 9900 where id = ?", productId);

		assertThat(this.jdbc.queryForMap("""
				select "productName", "presentedPrice" from "virtualOrderItem" where "virtualOrderId" = ?""", orderId))
			.containsEntry("productName", "보리차")
			.containsEntry("presentedPrice", 1_200);
		assertThat(this.jdbc.queryForObject("select \"totalAmount\" from \"virtualOrder\" where id = ?", Long.class,
				orderId))
			.isEqualTo(2_400L);
	}

	// ===== 구매 이벤트 (ROC-117, 공통 ADR-028) =====

	@Test
	@DisplayName("ROC-117: 주문을 저장하면 품목마다 virtual_purchase 1건을 주문 항목·주문·프로필·상품 카테고리 값으로 기록한다")
	void recordsVirtualPurchasePerItem() throws Exception {
		UUID consumerId = insertConsumer("active", "30대", "남");
		int noodleCategory = insertCategory();
		int dumplingCategory = insertCategory();
		UUID noodle = insertProduct(noodleCategory, "불맛 마라 비빔면", 4_500, "listed");
		UUID dumpling = insertProduct(dumplingCategory, "새우 물만두", 6_900, "listed");

		MvcResult result = order(consumerId, """
				{"purchasePath":"cart","items":[{"productId":"%s","quantity":2},{"productId":"%s","quantity":1}]}"""
			.formatted(noodle, dumpling))
			.andExpect(status().isCreated())
			.andReturn();

		UUID orderId = UUID.fromString(JsonPath.read(body(result), "$.id"));
		Instant createdAt = Instant.parse(JsonPath.read(body(result), "$.createdAt"));
		List<Map<String, Object>> events = this.jdbc.queryForList("""
				select id, "eventType", "consumerId", "productId", "categoryId", "ageGroup", gender, "presentedPrice",
				  quantity, "virtualOrderId", "occurredAt", "receivedAt"
				from "behaviorEvent" where "virtualOrderId" = ? order by "presentedPrice" asc""", orderId);
		assertThat(events).hasSize(2);
		assertPurchaseEvent(events.get(0), consumerId, noodle, noodleCategory, 4_500, 2, orderId, createdAt);
		assertPurchaseEvent(events.get(1), consumerId, dumpling, dumplingCategory, 6_900, 1, orderId, createdAt);
		assertThat(events.get(0).get("id")).isNotEqualTo(events.get(1).get("id"));
		assertThat(this.jdbc.queryForObject("select count(*) from \"behaviorEvent\" where \"consumerId\" = ?",
				Integer.class, consumerId))
			.isEqualTo(2);
	}

	/**
	 * 본문의 {@code LISTED}는 진열 중 상품, {@code HIDDEN}은 내린 상품으로 바꾼다. 진열 중 상품이 함께 있어도 이벤트가 없어야 한다.
	 */
	@ParameterizedTest(name = "{0}")
	@MethodSource("rejectedOrders")
	@DisplayName("ROC-117: 주문이 거부되면 구매 이벤트도 남기지 않는다")
	void rejectedOrderRecordsNoPurchaseEvent(String description, String consumerStatus, String bodyTemplate,
			int status, String code) throws Exception {
		UUID consumerId = insertConsumer(consumerStatus);
		int categoryId = insertCategory();
		UUID listed = insertProduct(categoryId, "보리차", 1_200, "listed");
		UUID hidden = insertProduct(categoryId, "옥수수차", 1_500, "hidden");
		String body = bodyTemplate.replace("LISTED", listed.toString())
			.replace("HIDDEN", hidden.toString())
			.replace("UNKNOWN", UUID.randomUUID().toString());

		assertError(order(consumerId, body).andReturn(), status, code);

		assertThat(this.jdbc.queryForObject("select count(*) from \"behaviorEvent\" where \"consumerId\" = ?",
				Integer.class, consumerId))
			.isZero();
	}

	static Stream<Arguments> rejectedOrders() {
		String listedItem = "{\"productId\":\"LISTED\",\"quantity\":1}";
		return Stream.of(
				arguments("내린 상품 포함", "active",
						"{\"purchasePath\":\"cart\",\"items\":[" + listedItem
								+ ",{\"productId\":\"HIDDEN\",\"quantity\":1}]}",
						400, "PRODUCT_NOT_LISTED"),
				arguments("없는 상품 포함", "active",
						"{\"purchasePath\":\"cart\",\"items\":[" + listedItem
								+ ",{\"productId\":\"UNKNOWN\",\"quantity\":1}]}",
						400, "PRODUCT_NOT_LISTED"),
				arguments("수량 100", "active",
						"{\"purchasePath\":\"direct\",\"items\":[{\"productId\":\"LISTED\",\"quantity\":100}]}", 400,
						"INVALID_QUANTITY"),
				arguments("본문 형식 오류", "active", "{\"purchasePath\":\"gift\",\"items\":[" + listedItem + "]}", 400,
						"INVALID_INPUT"),
				arguments("탈퇴한 소비자", "withdrawn", "{\"purchasePath\":\"direct\",\"items\":[" + listedItem + "]}",
						403, "ACCOUNT_WITHDRAWN"));
	}

	private static void assertPurchaseEvent(Map<String, Object> event, UUID consumerId, UUID productId, int categoryId,
			int presentedPrice, int quantity, UUID orderId, Instant createdAt) {
		assertThat(event).containsEntry("eventType", "virtual_purchase")
			.containsEntry("consumerId", consumerId)
			.containsEntry("productId", productId)
			.containsEntry("categoryId", categoryId)
			.containsEntry("ageGroup", "30대")
			.containsEntry("gender", "남")
			.containsEntry("presentedPrice", presentedPrice)
			.containsEntry("quantity", quantity)
			.containsEntry("virtualOrderId", orderId);
		assertThat(event.get("id")).isInstanceOf(UUID.class);
		assertThat(((Timestamp) event.get("occurredAt")).toInstant()).isEqualTo(createdAt);
		// 공통 ADR-028 결정 3: 구매 이벤트의 수신 시각도 주문 createdAt이다.
		assertThat(((Timestamp) event.get("receivedAt")).toInstant()).isEqualTo(createdAt);
	}

	// ===== 권한·계정 상태 =====

	@Test
	@DisplayName("토큰 없이 부르면 401 UNAUTHORIZED이고 아무것도 저장하지 않는다")
	void anonymousIsUnauthorized() throws Exception {
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		int before = countAllOrders();

		MvcResult result = this.mvc
			.perform(post(VIRTUAL_ORDERS).contentType(MediaType.APPLICATION_JSON).content(directOrder(productId, 1)))
			.andReturn();

		assertError(result, 401, "UNAUTHORIZED");
		assertThat(countAllOrders()).isEqualTo(before);
	}

	@ParameterizedTest
	@EnumSource(value = AccountRole.class, names = { "COMPANY", "OPERATOR" })
	@DisplayName("기업·운영자 토큰이면 경로 규칙(ROC-110)이 403 CONSUMER_ONLY로 막고 아무것도 저장하지 않는다")
	void companyAndOperatorAreConsumerOnly(AccountRole role) throws Exception {
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		UUID accountId = UUID.randomUUID();

		MvcResult result = this.mvc
			.perform(as(post(VIRTUAL_ORDERS), accountId, role).contentType(MediaType.APPLICATION_JSON)
				.content(directOrder(productId, 1)))
			.andReturn();

		assertError(result, 403, "CONSUMER_ONLY");
		assertThat(countOrders(accountId)).isZero();
	}

	@ParameterizedTest
	@EnumSource(value = AccountRole.class, names = { "COMPANY", "OPERATOR" })
	@DisplayName("경로 규칙을 거치지 않고 서비스를 불러도 기업·운영자는 403 FORBIDDEN(Ownership 이중 확인)이다")
	void serviceRejectsNonConsumer(AccountRole role) {
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		UUID accountId = UUID.randomUUID();
		VirtualOrderRequest request = new VirtualOrderRequest("direct",
				List.of(new VirtualOrderRequest.Item(productId.toString(), IntNode.valueOf(1))), null);

		assertThatExceptionOfType(BusinessException.class)
			.isThrownBy(() -> this.service.place(new AuthenticatedAccount(accountId, role), request, () -> newKey()))
			.satisfies((ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
		assertThat(countOrders(accountId)).isZero();
	}

	@Test
	@DisplayName("탈퇴한 소비자의 아직 유효한 토큰이면 403 ACCOUNT_WITHDRAWN이고 아무것도 저장하지 않는다")
	void withdrawnConsumerIsRejected() throws Exception {
		UUID consumerId = insertConsumer("withdrawn");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");

		MvcResult result = order(consumerId, directOrder(productId, 1)).andReturn();

		assertError(result, 403, "ACCOUNT_WITHDRAWN");
		assertThat(countOrders(consumerId)).isZero();
	}

	@Test
	@DisplayName("토큰의 소비자 계정이 없으면 401 UNAUTHORIZED이다(토큰 갱신과 같은 처리)")
	void unknownConsumerIsUnauthorized() throws Exception {
		UUID consumerId = UUID.randomUUID();
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");

		MvcResult result = order(consumerId, directOrder(productId, 1)).andReturn();

		assertError(result, 401, "UNAUTHORIZED");
		assertThat(countOrders(consumerId)).isZero();
	}

	// ===== 상품 상태: PRODUCT_NOT_LISTED =====

	@Test
	@DisplayName("없는 상품이 하나라도 있으면 400 PRODUCT_NOT_LISTED이고 아무것도 저장하지 않는다")
	void rejectsUnknownProduct() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID listed = insertProduct(insertCategory(), "보리차", 1_200, "listed");

		MvcResult result = order(consumerId, """
				{"purchasePath":"cart","items":[{"productId":"%s","quantity":1},{"productId":"%s","quantity":1}]}"""
			.formatted(listed, UUID.randomUUID()))
			.andReturn();

		assertError(result, 400, "PRODUCT_NOT_LISTED");
		assertThat(countOrders(consumerId)).isZero();
	}

	@Test
	@DisplayName("내린(hidden) 상품이 하나라도 있으면 400 PRODUCT_NOT_LISTED이고 아무것도 저장하지 않는다")
	void rejectsHiddenProduct() throws Exception {
		UUID consumerId = insertConsumer("active");
		int categoryId = insertCategory();
		UUID listed = insertProduct(categoryId, "보리차", 1_200, "listed");
		UUID hidden = insertProduct(categoryId, "옥수수차", 1_500, "hidden");

		MvcResult result = order(consumerId, """
				{"purchasePath":"cart","items":[{"productId":"%s","quantity":1},{"productId":"%s","quantity":1}]}"""
			.formatted(listed, hidden))
			.andReturn();

		assertError(result, 400, "PRODUCT_NOT_LISTED");
		assertThat(countOrders(consumerId)).isZero();
	}

	@Test
	@DisplayName("ROC-112 개선: 상품 50개 중 내린 상품이 하나 섞여도 400 PRODUCT_NOT_LISTED이고 아무것도 저장하지 않는다")
	void rejectsHiddenProductAmongManyItems() throws Exception {
		UUID consumerId = insertConsumer("active");
		List<UUID> productIds = insertListedProducts(49);
		productIds.add(25, insertProduct(insertCategory(), "옥수수차", 1_500, "hidden"));

		MvcResult result = order(consumerId, cartOrder(productIds)).andReturn();

		assertError(result, 400, "PRODUCT_NOT_LISTED");
		assertThat(JsonPath.<List<String>>read(body(result), "$.error.details.productIds"))
			.containsExactly(productIds.get(25).toString());
		assertThat(countOrders(consumerId)).isZero();
		assertThat(this.jdbc.queryForObject("select count(*) from \"behaviorEvent\" where \"consumerId\" = ?",
				Integer.class, consumerId))
			.isZero();
	}

	@Test
	@DisplayName("productId를 대문자로 보내도 같은 상품으로 찾는다")
	void acceptsUpperCaseProductId() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");

		order(consumerId, """
				{"purchasePath":"direct","items":[{"productId":"%s","quantity":1}]}"""
			.formatted(productId.toString().toUpperCase()))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.items[0].productId").value(productId.toString()));
	}

	// ===== 입력 검증: INVALID_INPUT =====

	/**
	 * 본문의 {@code P1}·{@code P2}는 진열 중인 상품 ID로 바꾼다. 상품 확인보다 입력 검증이 먼저라는 것도 함께 본다.
	 */
	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidBodies")
	@DisplayName("본문 형식 오류는 400 INVALID_INPUT이고 details.fields에 필드와 이유를 담으며 아무것도 저장하지 않는다")
	void rejectsInvalidBody(String description, String bodyTemplate, List<String> fields) throws Exception {
		UUID consumerId = insertConsumer("active");
		int categoryId = insertCategory();
		UUID first = insertProduct(categoryId, "보리차", 1_200, "listed");
		UUID second = insertProduct(categoryId, "옥수수차", 1_500, "listed");
		String body = bodyTemplate.replace("P1", first.toString()).replace("P2", second.toString());

		MvcResult result = order(consumerId, body).andReturn();

		assertInvalidFields(result, fields);
		assertThat(countOrders(consumerId)).isZero();
	}

	static Stream<Arguments> invalidBodies() {
		String item = "{\"productId\":\"P1\",\"quantity\":1}";
		return Stream.of(
				arguments("items 없음", "{\"purchasePath\":\"direct\"}", List.of("items")),
				arguments("items null", "{\"purchasePath\":\"direct\",\"items\":null}", List.of("items")),
				arguments("items 빈 배열", "{\"purchasePath\":\"direct\",\"items\":[]}", List.of("items")),
				arguments("items 원소 null", "{\"purchasePath\":\"direct\",\"items\":[" + item + ",null]}",
						List.of("items[1]")),
				arguments("purchasePath 없음", "{\"items\":[" + item + "]}", List.of("purchasePath")),
				arguments("purchasePath 빈 문자열", "{\"purchasePath\":\"\",\"items\":[" + item + "]}",
						List.of("purchasePath")),
				arguments("purchasePath 허용 밖", "{\"purchasePath\":\"gift\",\"items\":[" + item + "]}",
						List.of("purchasePath")),
				arguments("purchasePath 대문자", "{\"purchasePath\":\"DIRECT\",\"items\":[" + item + "]}",
						List.of("purchasePath")),
				arguments("payLabel 51자", "{\"purchasePath\":\"direct\",\"items\":[" + item + "],\"payLabel\":\""
						+ "가".repeat(51) + "\"}", List.of("payLabel")),
				arguments("productId 없음", "{\"purchasePath\":\"direct\",\"items\":[{\"quantity\":1}]}",
						List.of("items[0].productId")),
				arguments("productId uuid 형식 아님",
						"{\"purchasePath\":\"direct\",\"items\":[{\"productId\":\"abc\",\"quantity\":1}]}",
						List.of("items[0].productId")),
				arguments("productId 줄인 uuid(UUID.fromString은 받아 줌)",
						"{\"purchasePath\":\"direct\",\"items\":[{\"productId\":\"1-1-1-1-1\",\"quantity\":1}]}",
						List.of("items[0].productId")),
				arguments("같은 productId 두 번",
						"{\"purchasePath\":\"cart\",\"items\":[" + item + ",{\"productId\":\"P2\",\"quantity\":1},"
								+ "{\"productId\":\"P1\",\"quantity\":2}]}",
						List.of("items[2].productId")),
				arguments("quantity 없음", "{\"purchasePath\":\"direct\",\"items\":[{\"productId\":\"P1\"}]}",
						List.of("items[0].quantity")),
				arguments("quantity null",
						"{\"purchasePath\":\"direct\",\"items\":[{\"productId\":\"P1\",\"quantity\":null}]}",
						List.of("items[0].quantity")),
				arguments("quantity 소수",
						"{\"purchasePath\":\"direct\",\"items\":[{\"productId\":\"P1\",\"quantity\":1.5}]}",
						List.of("items[0].quantity")),
				arguments("quantity 문자열",
						"{\"purchasePath\":\"direct\",\"items\":[{\"productId\":\"P1\",\"quantity\":\"2\"}]}",
						List.of("items[0].quantity")),
				arguments("여러 오류를 한 번에", "{\"purchasePath\":\"gift\",\"payLabel\":\"" + "a".repeat(51)
						+ "\",\"items\":[{\"productId\":\"abc\"}," + item + "]}",
						List.of("purchasePath", "payLabel", "items[0].productId", "items[0].quantity")));
	}

	@Test
	@DisplayName("ROC-112 개선: items는 50개까지 받는다")
	void acceptsUpTo50Items() throws Exception {
		UUID consumerId = insertConsumer("active");
		List<UUID> productIds = insertListedProducts(50);

		MvcResult result = order(consumerId, cartOrder(productIds)).andExpect(status().isCreated())
			.andExpect(jsonPath("$.items.length()").value(50))
			.andExpect(jsonPath("$.totalAmount").value(1_200 * 50))
			.andReturn();

		UUID orderId = UUID.fromString(JsonPath.read(body(result), "$.id"));
		assertThat(this.jdbc.queryForObject("select count(*) from \"virtualOrderItem\" where \"virtualOrderId\" = ?",
				Integer.class, orderId))
			.isEqualTo(50);
	}

	@Test
	@DisplayName("ROC-112 개선: items가 51개면 400 INVALID_INPUT(fields: items)이고 주문·항목·이벤트를 남기지 않는다")
	void rejectsMoreThan50Items() throws Exception {
		UUID consumerId = insertConsumer("active");
		List<UUID> productIds = insertListedProducts(51);

		MvcResult result = order(consumerId, cartOrder(productIds)).andReturn();

		assertInvalidFields(result, List.of("items"));
		assertThat(countOrders(consumerId)).isZero();
		assertThat(this.jdbc.queryForObject("select count(*) from \"virtualOrderItem\" where \"productId\" = any(?)",
				Integer.class, (Object) productIds.toArray(UUID[]::new)))
			.isZero();
		assertThat(this.jdbc.queryForObject("select count(*) from \"behaviorEvent\" where \"consumerId\" = ?",
				Integer.class, consumerId))
			.isZero();
	}

	@Test
	@DisplayName("ROC-112 개선: items 상한 오류는 항목별 오류 없이 purchasePath·payLabel 오류와 함께 검사 순서대로 모아 알린다")
	void itemsLimitErrorIsCollectedWithOtherFields() throws Exception {
		UUID consumerId = insertConsumer("active");
		List<UUID> productIds = insertListedProducts(50);
		// 51번째 항목은 productId 형식이 틀렸지만 상한을 넘었으므로 항목별 오류(items[50].productId)는 나오지 않아야 한다.
		String body = cartOrder(productIds).replace("\"purchasePath\":\"cart\"",
				"\"purchasePath\":\"gift\",\"payLabel\":\"" + "a".repeat(51) + "\"")
			.replace("]}", ",{\"productId\":\"abc\",\"quantity\":1}]}");

		MvcResult result = order(consumerId, body).andReturn();

		assertError(result, 400, "INVALID_INPUT");
		List<String> fields = JsonPath.read(body(result), "$.error.details.fields[*].field");
		assertThat(fields).containsExactly("purchasePath", "items", "payLabel");
		assertThat(countOrders(consumerId)).isZero();
	}

	@Test
	@DisplayName("payLabel은 50자(코드 포인트 기준)까지 받는다")
	void acceptsPayLabelUpTo50Characters() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		// 이모지는 UTF-16으로 두 칸이지만 한 글자로 센다.
		String payLabel = "💳".repeat(50);

		order(consumerId, """
				{"purchasePath":"direct","items":[{"productId":"%s","quantity":1}],"payLabel":"%s"}"""
			.formatted(productId, payLabel))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.payLabel").value(payLabel));
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "", "{", "[]", "{\"purchasePath\":\"direct\",\"items\":{}}",
			"{\"purchasePath\":\"direct\",\"items\":[1]}" })
	@DisplayName("JSON으로 읽을 수 없거나 구조가 다른 본문은 400 INVALID_INPUT이다")
	void rejectsUnreadableBody(String body) throws Exception {
		UUID consumerId = insertConsumer("active");

		assertError(order(consumerId, body).andReturn(), 400, "INVALID_INPUT");
		assertThat(countOrders(consumerId)).isZero();
	}

	// ===== 입력 검증: INVALID_QUANTITY =====

	@ParameterizedTest(name = "quantity={0}")
	@ValueSource(strings = { "0", "-1", "100", "2147483648", "99999999999999999999" })
	@DisplayName("수량이 1~99 밖이면 400 INVALID_QUANTITY이고 아무것도 저장하지 않는다")
	void rejectsQuantityOutOfRange(String quantity) throws Exception {
		UUID consumerId = insertConsumer("active");
		int categoryId = insertCategory();
		UUID first = insertProduct(categoryId, "보리차", 1_200, "listed");
		UUID second = insertProduct(categoryId, "옥수수차", 1_500, "listed");

		MvcResult result = order(consumerId, """
				{"purchasePath":"cart","items":[{"productId":"%s","quantity":1},{"productId":"%s","quantity":%s}]}"""
			.formatted(first, second, quantity))
			.andReturn();

		assertError(result, 400, "INVALID_QUANTITY");
		assertThat(countOrders(consumerId)).isZero();
	}

	@ParameterizedTest(name = "quantity={0}")
	@ValueSource(ints = { 1, 99 })
	@DisplayName("수량 1과 99는 받는다")
	void acceptsQuantityBounds(int quantity) throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");

		order(consumerId, directOrder(productId, quantity)).andExpect(status().isCreated())
			.andExpect(jsonPath("$.items[0].quantity").value(quantity))
			.andExpect(jsonPath("$.totalAmount").value(1_200 * quantity));
	}

	@Test
	@DisplayName("다른 형식 오류가 함께 있으면 INVALID_INPUT을 먼저 돌려준다")
	void invalidInputComesBeforeInvalidQuantity() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");

		MvcResult result = order(consumerId, """
				{"purchasePath":"gift","items":[{"productId":"%s","quantity":0}]}""".formatted(productId))
			.andReturn();

		assertInvalidFields(result, List.of("purchasePath"));
	}

	// ===== 중복 요청: Idempotency-Key (ROC-126, 공통 ADR-012·ADR-028) =====

	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidKeys")
	@DisplayName("ROC-126: Idempotency-Key가 없거나 비었거나 255바이트를 넘으면 400 INVALID_INPUT(fields: Idempotency-Key)이고 아무것도 저장하지 않는다")
	void rejectsMissingOrInvalidKey(String description, String key) throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");

		MvcResult result = order(consumerId, key, directOrder(productId, 1)).andReturn();

		assertInvalidFields(result, List.of(IdempotencyService.HEADER));
		assertNothingSaved(consumerId);
	}

	static Stream<Arguments> invalidKeys() {
		return Stream.of(arguments("헤더 없음", null), arguments("빈 값", ""), arguments("공백뿐", "   "),
				arguments("256바이트", "k".repeat(IdempotencyService.MAX_KEY_LENGTH + 1)));
	}

	@Test
	@DisplayName("ROC-126: Idempotency-Key는 255바이트까지 받는다")
	void acceptsKeyOf255Bytes() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");

		order(consumerId, "k".repeat(IdempotencyService.MAX_KEY_LENGTH), directOrder(productId, 1))
			.andExpect(status().isCreated());
	}

	@Test
	@DisplayName("ROC-126: 검사 순서 — 탈퇴한 소비자는 헤더가 없어도 403 ACCOUNT_WITHDRAWN이다(소비자 상태 → 헤더)")
	void consumerStatusComesBeforeKey() throws Exception {
		UUID consumerId = insertConsumer("withdrawn");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");

		assertError(order(consumerId, null, directOrder(productId, 1)).andReturn(), 403, "ACCOUNT_WITHDRAWN");
	}

	@Test
	@DisplayName("ROC-126: 검사 순서 — 헤더가 없으면 본문 형식 오류보다 먼저 헤더만 알린다(헤더 → INVALID_INPUT)")
	void keyComesBeforeBodyValidation() throws Exception {
		UUID consumerId = insertConsumer("active");

		MvcResult result = order(consumerId, null, """
				{"purchasePath":"gift","items":[{"productId":"abc","quantity":0}]}""").andReturn();

		assertInvalidFields(result, List.of(IdempotencyService.HEADER));
	}

	@Test
	@DisplayName("ROC-126: 같은 키·같은 본문으로 다시 보내면 처음 201 본문을 그대로 돌려주고 주문·구매 이벤트를 새로 만들지 않는다")
	void replaysSameKeyAndBody() throws Exception {
		UUID consumerId = insertConsumer("active");
		int categoryId = insertCategory();
		UUID noodle = insertProduct(categoryId, "불맛 마라 비빔면", 4_500, "listed");
		UUID dumpling = insertProduct(categoryId, "새우 물만두", 6_900, "listed");
		// 응답 항목 순서가 상품 ID 순서와 다르게 되도록 큰 ID를 앞에 둔다(재생 응답도 요청 순서여야 한다).
		List<UUID> requestOrder = (noodle.toString().compareTo(dumpling.toString()) > 0) ? List.of(noodle, dumpling)
				: List.of(dumpling, noodle);
		String body = """
				{"purchasePath":"cart","items":[{"productId":"%s","quantity":2},{"productId":"%s","quantity":1}],
				 "payLabel":"내일페이"}""".formatted(requestOrder.get(0), requestOrder.get(1));
		String key = newKey();

		MvcResult first = order(consumerId, key, body).andExpect(status().isCreated()).andReturn();
		UUID orderId = UUID.fromString(JsonPath.read(body(first), "$.id"));
		List<UUID> eventIds = eventIds(consumerId);

		MvcResult second = order(consumerId, key, body).andExpect(status().isCreated()).andReturn();

		assertThat(body(second)).isEqualTo(body(first));
		assertThat((String) JsonPath.read(body(second), "$.items[0].productId"))
			.isEqualTo(requestOrder.get(0).toString());
		assertThat(countOrders(consumerId)).isEqualTo(1);
		assertThat(eventIds).hasSize(2);
		assertThat(eventIds(consumerId)).containsExactlyInAnyOrderElementsOf(eventIds);
		assertThat(this.jdbc.queryForObject("""
				select count(*) from "behaviorEvent" where "virtualOrderId" = ?""", Integer.class, orderId))
			.isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-126: 요청 해시는 정규화한 본문이다 — productId 대소문자, 무시하는 필드, 필드 순서, payLabel 생략과 null은 같은 요청이다")
	void hashUsesNormalizedBody() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		String key = newKey();

		MvcResult first = order(consumerId, key, """
				{"purchasePath":"direct","items":[{"productId":"%s","quantity":2}]}""".formatted(productId))
			.andExpect(status().isCreated())
			.andReturn();
		MvcResult second = order(consumerId, key, """
				{"items":[{"quantity":2,"price":1,"productId":"%s"}],"payLabel":null,"purchasePath":"direct",
				 "totalAmount":1}""".formatted(productId.toString().toUpperCase()))
			.andExpect(status().isCreated())
			.andReturn();

		assertThat(body(second)).isEqualTo(body(first));
		assertThat(countOrders(consumerId)).isEqualTo(1);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("changedBodies")
	@DisplayName("ROC-126: 같은 키로 다른 본문을 보내면 409 CONFLICT(details 없음)이고 새 주문을 만들지 않는다")
	void rejectsSameKeyWithDifferentBody(String description, String changedTemplate) throws Exception {
		UUID consumerId = insertConsumer("active");
		int categoryId = insertCategory();
		UUID first = insertProduct(categoryId, "보리차", 1_200, "listed");
		UUID second = insertProduct(categoryId, "옥수수차", 1_500, "listed");
		String key = newKey();
		order(consumerId, key, """
				{"purchasePath":"cart","items":[{"productId":"%s","quantity":1},{"productId":"%s","quantity":1}],
				 "payLabel":"내일페이"}""".formatted(first, second))
			.andExpect(status().isCreated());

		MvcResult result = order(consumerId, key,
				changedTemplate.replace("P1", first.toString()).replace("P2", second.toString()))
			.andReturn();

		assertError(result, 409, "CONFLICT");
		assertThat(JsonPath.<Map<String, Object>>read(body(result), "$.error.details")).isEmpty();
		assertThat(countOrders(consumerId)).isEqualTo(1);
		assertThat(eventIds(consumerId)).hasSize(2);
	}

	static Stream<Arguments> changedBodies() {
		return Stream.of(
				arguments("수량이 다름", """
						{"purchasePath":"cart","items":[{"productId":"P1","quantity":2},{"productId":"P2","quantity":1}],
						 "payLabel":"내일페이"}"""),
				arguments("항목 순서가 다름", """
						{"purchasePath":"cart","items":[{"productId":"P2","quantity":1},{"productId":"P1","quantity":1}],
						 "payLabel":"내일페이"}"""),
				arguments("payLabel이 다름", """
						{"purchasePath":"cart","items":[{"productId":"P1","quantity":1},{"productId":"P2","quantity":1}],
						 "payLabel":"다른페이"}"""),
				arguments("본문 형식 오류", """
						{"purchasePath":"gift","items":[{"productId":"P1","quantity":1}]}"""));
	}

	@Test
	@DisplayName("ROC-126: 다른 키로 같은 본문을 보내면 반복 구매로 보고 주문을 2건 만든다(AC-09·BR-007)")
	void differentKeysCreateSeparateOrders() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		String body = directOrder(productId, 1);

		MvcResult first = order(consumerId, newKey(), body).andExpect(status().isCreated()).andReturn();
		MvcResult second = order(consumerId, newKey(), body).andExpect(status().isCreated()).andReturn();

		assertThat((String) JsonPath.read(body(second), "$.id")).isNotEqualTo(JsonPath.read(body(first), "$.id"));
		assertThat(countOrders(consumerId)).isEqualTo(2);
		assertThat(eventIds(consumerId)).hasSize(2);
	}

	@Test
	@DisplayName("ROC-126: 다른 소비자가 같은 키를 써도 서로 별개의 주문이다")
	void sameKeyOfDifferentConsumersIsIndependent() throws Exception {
		UUID consumerA = insertConsumer("active");
		UUID consumerB = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		String key = newKey();

		MvcResult a = order(consumerA, key, directOrder(productId, 1)).andExpect(status().isCreated()).andReturn();
		MvcResult b = order(consumerB, key, directOrder(productId, 2)).andExpect(status().isCreated()).andReturn();

		assertThat((String) JsonPath.read(body(b), "$.id")).isNotEqualTo(JsonPath.read(body(a), "$.id"));
		assertThat(countOrders(consumerA)).isEqualTo(1);
		assertThat(countOrders(consumerB)).isEqualTo(1);
		assertThat((Integer) JsonPath.read(body(b), "$.items[0].quantity")).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-126: 같은 키로 동시에 보내도 주문은 1건이고 모두 같은 201 본문을 받는다")
	void concurrentSameKeyCreatesOneOrder() throws Exception {
		int requestCount = 6;
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		String key = newKey();
		String body = directOrder(productId, 1);
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(requestCount);
		try {
			List<Future<MvcResult>> futures = new ArrayList<>();
			for (int i = 0; i < requestCount; i++) {
				futures.add(executor.submit(() -> {
					start.await();
					return order(consumerId, key, body).andReturn();
				}));
			}
			start.countDown();

			Set<String> bodies = new HashSet<>();
			for (Future<MvcResult> future : futures) {
				MvcResult result = future.get(30, TimeUnit.SECONDS);
				assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(201);
				bodies.add(body(result));
			}
			assertThat(bodies).hasSize(1);
			assertThat(countOrders(consumerId)).isEqualTo(1);
			assertThat(eventIds(consumerId)).hasSize(1);
		}
		finally {
			executor.shutdownNow();
		}
	}

	@Test
	@DisplayName("ROC-126: 주문 뒤 상품을 내리고 이름·가격이 바뀌어도 같은 키 재요청은 처음 201 본문을 재생한다(productStatus만 지금 값, ROC-309)")
	void replaysAfterProductHidden() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		String key = newKey();
		String body = directOrder(productId, 2);
		MvcResult first = order(consumerId, key, body).andExpect(status().isCreated()).andReturn();

		this.jdbc.update(
				"update product set status = 'hidden', \"hiddenAt\" = now(), name = '보리차 리뉴얼', price = 9900 where id = ?",
				productId);
		MvcResult second = order(consumerId, key, body).andExpect(status().isCreated()).andReturn();

		// 재생 본문은 저장한 주문으로 다시 만든다. 품목의 진열 상태·대표 이미지는 지금 상품 값이라(ROC-309) 진열 상태만 바뀐다.
		assertThat(body(second)).isEqualTo(
				body(first).replace("\"productStatus\":\"listed\"", "\"productStatus\":\"hidden\""));
		assertThat(countOrders(consumerId)).isEqualTo(1);
		assertThat(eventIds(consumerId)).hasSize(1);
		// 새 키로 같은 본문을 보내면 지금 상태로 검사해 거부한다.
		assertError(order(consumerId, newKey(), body).andReturn(), 400, "PRODUCT_NOT_LISTED");
	}

	@Test
	@DisplayName("ROC-126: 내린 상품과 없는 상품이 섞이면 400 PRODUCT_NOT_LISTED, details.productIds에 요청 순서대로 모두 담고 아무것도 저장하지 않는다")
	void reportsAllUnlistedProductIdsInRequestOrder() throws Exception {
		UUID consumerId = insertConsumer("active");
		int categoryId = insertCategory();
		UUID listed = insertProduct(categoryId, "보리차", 1_200, "listed");
		UUID otherListed = insertProduct(categoryId, "현미차", 1_300, "listed");
		UUID hidden = insertProduct(categoryId, "옥수수차", 1_500, "listed");
		this.jdbc.update("update product set status = 'hidden', \"hiddenAt\" = now() where id = ?", hidden);
		UUID unknown = UUID.randomUUID();
		String body = """
				{"purchasePath":"cart","items":[{"productId":"%s","quantity":1},{"productId":"%s","quantity":1},
				 {"productId":"%s","quantity":1},{"productId":"%s","quantity":1}]}"""
			.formatted(listed, unknown, otherListed, hidden.toString().toUpperCase());

		MvcResult result = order(consumerId, body).andReturn();

		assertError(result, 400, "PRODUCT_NOT_LISTED");
		assertThat(JsonPath.<Map<String, Object>>read(body(result), "$.error.details")).containsOnlyKeys("productIds");
		assertThat(JsonPath.<List<String>>read(body(result), "$.error.details.productIds"))
			.containsExactly(unknown.toString(), hidden.toString());
		assertNothingSaved(consumerId);
		assertThat(this.jdbc.queryForObject("select count(*) from \"virtualOrderItem\" where \"productId\" = any(?)",
				Integer.class, (Object) new UUID[] { listed, otherListed, hidden }))
			.isZero();
	}

	@Test
	@DisplayName("ROC-126: 업무 오류로 실패한 키는 기록이 남지 않아, 같은 키로 고친 본문을 보내면 201이다")
	void failedKeyCanBeRetriedWithFixedBody() throws Exception {
		UUID consumerId = insertConsumer("active");
		int categoryId = insertCategory();
		UUID listed = insertProduct(categoryId, "보리차", 1_200, "listed");
		UUID hidden = insertProduct(categoryId, "옥수수차", 1_500, "hidden");
		String key = newKey();

		assertError(order(consumerId, key, """
				{"purchasePath":"cart","items":[{"productId":"%s","quantity":1},{"productId":"%s","quantity":1}]}"""
			.formatted(listed, hidden)).andReturn(), 400, "PRODUCT_NOT_LISTED");
		assertError(order(consumerId, key, directOrder(listed, 100)).andReturn(), 400, "INVALID_QUANTITY");
		assertThat(countIdempotencyRecords(consumerId)).isZero();

		order(consumerId, key, directOrder(listed, 1)).andExpect(status().isCreated());

		assertThat(countOrders(consumerId)).isEqualTo(1);
		assertThat(countIdempotencyRecords(consumerId)).isEqualTo(1);
	}

	// ===== 도우미 =====

	private static void assertInvalidFields(MvcResult result, List<String> fields) throws Exception {
		assertError(result, 400, "INVALID_INPUT");
		String body = body(result);
		List<Map<String, Object>> actual = JsonPath.read(body, "$.error.details.fields");
		assertThat(actual).allSatisfy((field) -> assertThat(field).containsOnlyKeys("field", "reason"));
		assertThat(actual).extracting((field) -> field.get("field")).containsExactlyInAnyOrderElementsOf(fields);
		assertThat(actual).extracting((field) -> (String) field.get("reason")).allMatch((reason) -> !reason.isBlank());
	}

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
		assertThat((Object) JsonPath.read(body, "$.error.details")).isInstanceOf(Map.class);
	}

	private int countAllOrders() {
		return this.jdbc.queryForObject("select count(*) from \"virtualOrder\"", Integer.class);
	}

	/** 요청마다 새 Idempotency-Key를 붙여 주문한다. */
	private ResultActions order(UUID consumerId, String body) throws Exception {
		return order(consumerId, newKey(), body);
	}

	/**
	 * @param key Idempotency-Key 헤더 값. {@code null}이면 헤더를 보내지 않는다
	 */
	private ResultActions order(UUID consumerId, String key, String body) throws Exception {
		MockHttpServletRequestBuilder request = as(post(VIRTUAL_ORDERS), consumerId, AccountRole.CONSUMER)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body);
		if (key != null) {
			request.header(IdempotencyService.HEADER, key);
		}
		return this.mvc.perform(request);
	}

	private static String newKey() {
		return "order-" + UUID.randomUUID();
	}

	/** 주문·구매 이벤트·멱등 기록이 하나도 없다. */
	private void assertNothingSaved(UUID consumerId) {
		assertThat(countOrders(consumerId)).isZero();
		assertThat(eventIds(consumerId)).isEmpty();
		assertThat(countIdempotencyRecords(consumerId)).isZero();
	}

	private List<UUID> eventIds(UUID consumerId) {
		return this.jdbc.queryForList("select id from \"behaviorEvent\" where \"consumerId\" = ?", UUID.class,
				consumerId);
	}

	private int countIdempotencyRecords(UUID consumerId) {
		return this.jdbc.queryForObject("select count(*) from \"idempotencyRecord\" where \"accountId\" = ?",
				Integer.class, consumerId);
	}

	private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, UUID accountId, AccountRole role) {
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.tokens.issueAccessToken(accountId, role));
	}

	private static String directOrder(UUID productId, int quantity) {
		return """
				{"purchasePath":"direct","items":[{"productId":"%s","quantity":%d}],"payLabel":"내일페이"}"""
			.formatted(productId, quantity);
	}

	/** 상품마다 수량 1인 장바구니 주문 본문. */
	private static String cartOrder(List<UUID> productIds) {
		String items = productIds.stream()
			.map((productId) -> "{\"productId\":\"%s\",\"quantity\":1}".formatted(productId))
			.collect(Collectors.joining(","));
		return "{\"purchasePath\":\"cart\",\"items\":[" + items + "]}";
	}

	/** 한 카테고리에 1,200원짜리 진열 중 상품을 count개 넣는다. */
	private List<UUID> insertListedProducts(int count) {
		int categoryId = insertCategory();
		List<UUID> productIds = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			productIds.add(insertProduct(categoryId, "보리차 " + i, 1_200, "listed"));
		}
		return productIds;
	}

	/** 시각의 한국 날짜를 yyyyMMdd로. */
	private static String kstDate(Instant instant) {
		return LocalDate.ofInstant(instant, KST).format(DateTimeFormatter.BASIC_ISO_DATE);
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	private int countOrders(UUID consumerId) {
		return this.jdbc.queryForObject("select count(*) from \"virtualOrder\" where \"consumerId\" = ?", Integer.class,
				consumerId);
	}

	private UUID insertConsumer(String status) {
		return insertConsumer(status, "20대", "여");
	}

	private UUID insertConsumer(String status, String ageGroup, String gender) {
		return this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender, status) values (?, ?, ?, ?) returning id""",
				UUID.class, "소비자-" + UUID.randomUUID(), ageGroup, gender, status);
	}

	/** 대분류(depth 1) 카테고리를 새로 넣는다. */
	private int insertCategory() {
		return this.jdbc.queryForObject(
				"insert into category (depth, name, \"naverCategoryCode\") values (1, ?, 'T-' || gen_random_uuid()) returning id", Integer.class,
				"카테고리-" + UUID.randomUUID());
	}

	/** 기존 상품(existing, 기업 없음) 한 행을 넣는다. */
	private UUID insertProduct(int categoryId, String name, int price, String status) {
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1) returning id""", UUID.class,
				"test/" + UUID.randomUUID() + ".png");
		return this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", name, price, "unitLabel", description,
				  "mainProductImageId", status, "hiddenAt")
				values ('existing', ?, ?, ?, '1개', '상품 설명', ?, ?, case when cast(? as text) = 'hidden' then now() end)
				returning id""", UUID.class, categoryId, name, price, imageId, status, status);
	}

}
