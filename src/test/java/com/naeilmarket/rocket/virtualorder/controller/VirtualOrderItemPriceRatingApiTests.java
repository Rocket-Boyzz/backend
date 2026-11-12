package com.naeilmarket.rocket.virtualorder.controller;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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
import com.naeilmarket.rocket.dashboard.MetricsTestData;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * ROC-314: 가상 주문 품목에 붙은 상품 종류({@code productType})와 내 가격 평가({@code priceRating}, 평가 전 {@code null})를
 * PostgreSQL 17(Testcontainers)까지 거쳐 확인한다(docs/adr/2026-11-12-price-rating.md). 대상은 같은 품목 모양을 쓰는 세 응답이다:
 * {@code POST /virtual-orders}(처음 201과 같은 키 재생), {@code GET /virtual-orders}, {@code GET /virtual-orders/{id}}.
 *
 * <p>
 * TC 시나리오 없음: ROC-314 — QA TC·{@code .feature}가 아직 없다(FR-028은 4~5주차에 추가). 일반 통합 테스트로 쓴다(bdd-test
 * "시나리오가 없을 때"). 목록이 품목 수만큼 쿼리를 늘리지 않는지는 ROC-309 테스트의 JDBC 문장 수 세기 장치를 그대로 쓴다.
 */
@SpringBootTest(properties = "rocket.storage.public-base-url=" + VirtualOrderItemProductApiTests.IMAGE_BASE_URL + "/")
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, VirtualOrderItemProductApiTests.StatementCounting.class })
class VirtualOrderItemPriceRatingApiTests {

	private static final String VIRTUAL_ORDERS = "/api/v1/virtual-orders";

	// 주문 응답(POST·상세)의 품목 배열과 목록 응답 첫 주문의 품목 배열.
	private static final String ORDER_ITEMS = "$.items";

	private static final String LISTED_ITEMS = "$.items[0].items";

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	private MetricsTestData data;

	@BeforeEach
	void createTestData() {
		this.data = new MetricsTestData(this.jdbc);
	}

	@Test
	@DisplayName("ROC-314: 주문 생성·상세·목록의 품목마다 productType이 있고, 평가 전 priceRating은 키는 있으되 null이다")
	void itemsHaveProductTypeAndNullRatingBeforeRating() throws Exception {
		UUID consumerId = this.data.insertConsumer();
		TestProduct upcoming = this.data.insertListedProduct(this.data.insertCompany(), Instant.now());
		TestProduct existing = this.data.insertExistingProduct();
		String key = "order-" + UUID.randomUUID();

		String placed = placeOrder(consumerId, key, upcoming, existing);
		String orderId = JsonPath.read(placed, "$.id");
		String detail = body(detail(consumerId, orderId));
		String listed = body(list(consumerId));

		for (List<Map<String, Object>> items : List.of(items(placed, ORDER_ITEMS), items(detail, ORDER_ITEMS),
				items(listed, LISTED_ITEMS))) {
			assertThat(items.get(0)).containsOnlyKeys("productId", "productName", "presentedPrice", "quantity",
					"imageUrl", "productStatus", "productType", "priceRating")
				.containsEntry("productType", "upcoming")
				.containsEntry("priceRating", null);
			assertThat(items.get(1)).containsEntry("productType", "existing").containsEntry("priceRating", null);
		}
		assertThat(detail).isEqualTo(placed);
	}

	@Test
	@DisplayName("ROC-314: 평가한 품목만 priceRating이 값이 되고(상세·목록·같은 키 재생), 평가하지 않은 품목은 null이다")
	void ratedItemShowsRating() throws Exception {
		UUID consumerId = this.data.insertConsumer();
		TestProduct upcoming = this.data.insertListedProduct(this.data.insertCompany(), Instant.now());
		TestProduct otherUpcoming = this.data.insertListedProduct(this.data.insertCompany(), Instant.now());
		TestProduct existing = this.data.insertExistingProduct();
		String key = "order-" + UUID.randomUUID();
		String placed = placeOrder(consumerId, key, upcoming, otherUpcoming, existing);
		String orderId = JsonPath.read(placed, "$.id");

		MvcResult rated = this.mvc
			.perform(as(post(VIRTUAL_ORDERS + "/" + orderId + "/price-ratings"), consumerId)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"productId\":\"%s\",\"rating\":\"cheap\"}".formatted(upcoming.id())))
			.andReturn();
		assertThat(rated.getResponse().getStatus()).as(body(rated)).isEqualTo(201);

		List<List<Map<String, Object>>> responses = List.of(items(body(detail(consumerId, orderId)), ORDER_ITEMS),
				items(body(list(consumerId)), LISTED_ITEMS),
				items(placeOrder(consumerId, key, upcoming, otherUpcoming, existing), ORDER_ITEMS));
		for (List<Map<String, Object>> items : responses) {
			assertThat(items.stream().map((item) -> item.get("productId")).toList()).containsExactly(
					upcoming.id().toString(), otherUpcoming.id().toString(), existing.id().toString());
			// 품목 순서(position)는 그대로고, 평가한 첫 품목만 값이다.
			assertThat(items.stream().map((item) -> item.get("priceRating")).toList()).containsExactly("cheap", null,
					null);
			assertThat(items.stream().map((item) -> item.get("productType")).toList()).containsExactly("upcoming",
					"upcoming", "existing");
		}
	}

	@Test
	@DisplayName("ROC-314: 같은 상품을 담은 다른 주문의 평가는 이 주문 품목에 나오지 않는다(주문과 상품 한 쌍마다 따로)")
	void ratingIsPerOrder() throws Exception {
		UUID consumerId = this.data.insertConsumer();
		TestProduct upcoming = this.data.insertListedProduct(this.data.insertCompany(), Instant.now());
		String firstOrder = JsonPath.read(placeOrder(consumerId, "order-" + UUID.randomUUID(), upcoming), "$.id");
		String secondOrder = JsonPath.read(placeOrder(consumerId, "order-" + UUID.randomUUID(), upcoming), "$.id");
		this.jdbc.update("""
				insert into "priceRating" ("virtualOrderId", "productId", rating) values (?::uuid, ?, 'expensive')
				""", firstOrder, upcoming.id());

		assertThat((String) JsonPath.read(body(detail(consumerId, firstOrder)), "$.items[0].priceRating"))
			.isEqualTo("expensive");
		assertThat((String) JsonPath.read(body(detail(consumerId, secondOrder)), "$.items[0].priceRating")).isNull();
	}

	@Test
	@DisplayName("ROC-314: 목록 조회의 SQL 수는 평가·품목·주문 수와 무관하다(N+1 없음)")
	void listQueryCountDoesNotGrowWithRatings() throws Exception {
		UUID small = this.data.insertConsumer();
		placeOrder(small, "order-" + UUID.randomUUID(),
				this.data.insertListedProduct(this.data.insertCompany(), Instant.now()));
		UUID large = this.data.insertConsumer();
		for (int order = 0; order < 3; order++) {
			TestProduct first = this.data.insertListedProduct(this.data.insertCompany(), Instant.now());
			TestProduct second = this.data.insertListedProduct(this.data.insertCompany(), Instant.now());
			String orderId = JsonPath.read(
					placeOrder(large, "order-" + UUID.randomUUID(), first, second, this.data.insertExistingProduct()),
					"$.id");
			for (TestProduct rated : List.of(first, second)) {
				this.jdbc.update("""
						insert into "priceRating" ("virtualOrderId", "productId", rating) values (?::uuid, ?, 'fair')
						""", orderId, rated.id());
			}
		}

		int smallCount = countStatements(() -> assertList(list(small), 1));
		int largeCount = countStatements(() -> assertList(list(large), 9));

		// 세는 장치가 실제로 SQL을 세는지(0 == 0으로 통과하지 않는지)도 본다.
		assertThat(smallCount).isPositive();
		assertThat(largeCount).isEqualTo(smallCount);
	}

	// ===== 도우미 =====

	private static void assertList(MvcResult result, int itemCount) throws Exception {
		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(200);
		assertThat(JsonPath.<List<String>>read(body(result), "$.items[*].items[*].productType")).hasSize(itemCount);
	}

	private static int countStatements(ThrowingRunnable action) throws Exception {
		VirtualOrderItemProductApiTests.StatementCounting.COUNT.set(0);
		try {
			action.run();
			return VirtualOrderItemProductApiTests.StatementCounting.COUNT.get();
		}
		finally {
			VirtualOrderItemProductApiTests.StatementCounting.COUNT.remove();
		}
	}

	private MvcResult detail(UUID consumerId, String orderId) throws Exception {
		return this.mvc.perform(as(get(VIRTUAL_ORDERS + "/" + orderId), consumerId)).andReturn();
	}

	private MvcResult list(UUID consumerId) throws Exception {
		return this.mvc.perform(as(get(VIRTUAL_ORDERS), consumerId)).andReturn();
	}

	/** 주어진 Idempotency-Key로 주문하고 201 응답 본문을 돌려준다. 같은 키로 다시 부르면 처음 주문의 재생이다. */
	private String placeOrder(UUID consumerId, String idempotencyKey, TestProduct... products) throws Exception {
		StringBuilder items = new StringBuilder();
		for (TestProduct product : products) {
			if (items.length() > 0) {
				items.append(',');
			}
			items.append("{\"productId\":\"%s\",\"quantity\":1}".formatted(product.id()));
		}
		MvcResult result = this.mvc
			.perform(as(post(VIRTUAL_ORDERS), consumerId).header(IdempotencyService.HEADER, idempotencyKey)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"purchasePath\":\"cart\",\"items\":[" + items + "]}"))
			.andReturn();
		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(201);
		return body(result);
	}

	private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, UUID consumerId) {
		return request.header(HttpHeaders.AUTHORIZATION,
				"Bearer " + this.tokens.issueAccessToken(consumerId, AccountRole.CONSUMER));
	}

	/** 응답 본문의 품목 배열({@code path}). */
	private static List<Map<String, Object>> items(String json, String path) {
		return JsonPath.read(json, path);
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	@FunctionalInterface
	private interface ThrowingRunnable {

		void run() throws Exception;

	}

}
