package com.naeilmarket.rocket.virtualorder.controller;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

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
 * ROC-338: 소비자 본인 가상 주문 누적 합계 {@code GET /api/v1/virtual-orders/summary}(마이페이지 "지킨 돈", 공통 ADR-077 제안)를
 * PostgreSQL 17(Testcontainers)까지 거쳐 확인한다. {@code { totalAmount, orderCount }}는 본인 주문 전체의 합(원, 정수)과 주문 수다.
 * 확인 순서는 주문 조회와 같다(ADR 2026-11-02-virtual-order-lookup). 소비자·카테고리·상품·주문은 테스트마다 새로 넣는다.
 */
// properties를 StatementCounting을 가져다 쓰는 VirtualOrderItemPriceRatingApiTests와 같게 둬 Spring 컨텍스트와 Postgres 컨테이너를 함께 쓴다. 다르면
// 하나 더 뜬다. VirtualOrderItemProductApiTests는 StatementCounting을 자기 안에 중첩 선언해 이 둘과 컨텍스트가 다르다(공유 불가).
@SpringBootTest(properties = "rocket.storage.public-base-url=" + VirtualOrderItemProductApiTests.IMAGE_BASE_URL + "/")
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, VirtualOrderItemProductApiTests.StatementCounting.class })
class VirtualOrderSummaryApiTests {

	private static final String VIRTUAL_ORDERS = "/api/v1/virtual-orders";

	private static final String SUMMARY = VIRTUAL_ORDERS + "/summary";

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Test
	@DisplayName("ROC-338: 본인 주문 전체의 totalAmount 합과 주문 수를 { totalAmount, orderCount } 정수로 준다. 주문 수는 품목 수가 아니라 주문 행 수다(합계는 int를 넘어도 된다)")
	void sumsTotalAmountAndCountsOrders() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		UUID second = insertProduct(insertCategory(), "옥수수차", 1_500, "listed");
		insertOrder(consumerId, 1_200, 1);
		insertOrder(consumerId, 4_500, 3);
		insertOrder(consumerId, 3_000_000_000L, 2);
		// 실제 주문 API로 만든 주문(품목 2개, 합계 1200 + 1500 × 2 = 4200)도 더해진다.
		placeOrder(consumerId, """
				{"purchasePath":"cart","items":[{"productId":"%s","quantity":1},{"productId":"%s","quantity":2}],"payLabel":"내일페이"}"""
			.formatted(productId, second));

		MvcResult result = summary(consumerId);

		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(200);
		assertThat(result.getResponse().getContentType()).startsWith("application/json");
		assertThat(JsonPath.<Map<String, Object>>read(body(result), "$")).containsOnlyKeys("totalAmount", "orderCount");
		assertThat(body(result)).contains("\"totalAmount\":3000009900").contains("\"orderCount\":4");
		assertThat(JsonPath.<Number>read(body(result), "$.totalAmount").longValue()).isEqualTo(3_000_009_900L);
		assertThat(JsonPath.<Integer>read(body(result), "$.orderCount")).isEqualTo(4);
	}

	@Test
	@DisplayName("ROC-338: 주문이 없으면 { totalAmount: 0, orderCount: 0 }이다")
	void noOrdersIsZero() throws Exception {
		MvcResult result = summary(insertConsumer("active"));

		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(200);
		assertThat(body(result)).contains("\"totalAmount\":0").contains("\"orderCount\":0");
		assertThat(JsonPath.<Number>read(body(result), "$.totalAmount").longValue()).isZero();
		assertThat(JsonPath.<Integer>read(body(result), "$.orderCount")).isZero();
	}

	@Test
	@DisplayName("ROC-338: 다른 소비자의 주문은 합계·주문 수에 넣지 않는다. 쿼리의 consumerId 값도 무시하고 토큰의 소비자만 쓴다")
	void excludesOtherConsumersOrders() throws Exception {
		UUID consumerId = insertConsumer("active");
		UUID other = insertConsumer("active");
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		insertOrder(consumerId, 1_200, 1);
		insertOrder(other, 9_000, 1);
		insertOrder(other, 8_000, 1);

		MvcResult own = this.mvc
			.perform(as(get(SUMMARY).param("consumerId", other.toString()), consumerId, AccountRole.CONSUMER))
			.andReturn();
		MvcResult othersOwn = summary(other);

		assertThat(JsonPath.<Number>read(body(own), "$.totalAmount").longValue()).isEqualTo(1_200L);
		assertThat(JsonPath.<Integer>read(body(own), "$.orderCount")).isEqualTo(1);
		assertThat(JsonPath.<Number>read(body(othersOwn), "$.totalAmount").longValue()).isEqualTo(17_000L);
		assertThat(JsonPath.<Integer>read(body(othersOwn), "$.orderCount")).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-338: /virtual-orders/summary는 /virtual-orders/{virtualOrderId}에 주문 ID로 잡혀 400 INVALID_INPUT이 되지 않는다")
	void summaryIsNotTreatedAsOrderId() throws Exception {
		MvcResult result = summary(insertConsumer("active"));

		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(200);
		assertThat(body(result)).doesNotContain("INVALID_INPUT").doesNotContain("virtualOrderId");
		// 주문 상세는 그대로 uuid 형식을 검사한다.
		MvcResult detail = this.mvc
			.perform(as(get(VIRTUAL_ORDERS + "/not-a-uuid"), insertConsumer("active"), AccountRole.CONSUMER))
			.andReturn();
		assertError(detail, 400, "INVALID_INPUT");
	}

	@ParameterizedTest
	@EnumSource(value = AccountRole.class, names = { "COMPANY", "OPERATOR" })
	@DisplayName("ROC-338: 기업·운영자 토큰이면 403 CONSUMER_ONLY이다")
	void companyAndOperatorAreConsumerOnly(AccountRole role) throws Exception {
		assertError(this.mvc.perform(as(get(SUMMARY), UUID.randomUUID(), role)).andReturn(), 403, "CONSUMER_ONLY");
	}

	@Test
	@DisplayName("ROC-338: 토큰 없이 부르면 401 UNAUTHORIZED이다")
	void anonymousIsUnauthorized() throws Exception {
		assertError(this.mvc.perform(get(SUMMARY)).andReturn(), 401, "UNAUTHORIZED");
	}

	@Test
	@DisplayName("ROC-338: 탈퇴한 소비자의 유효한 토큰이면 본인 주문이 있어도 403 ACCOUNT_WITHDRAWN이다")
	void withdrawnConsumerIsRejected() throws Exception {
		UUID consumerId = insertConsumer("active");
		insertOrder(consumerId, 1_200, 1);
		this.jdbc.update("update consumer set status = 'withdrawn' where id = ?", consumerId);

		assertError(summary(consumerId), 403, "ACCOUNT_WITHDRAWN");
	}

	@Test
	@DisplayName("ROC-338: 토큰의 소비자 계정이 없으면 401 UNAUTHORIZED이다(주문 조회와 같은 처리)")
	void unknownConsumerIsUnauthorized() throws Exception {
		assertError(summary(UUID.randomUUID()), 401, "UNAUTHORIZED");
	}

	@Test
	@DisplayName("ROC-338: 합계는 주문·품목 수와 무관하게 집계 쿼리 한 번이다(품목 N+1 없음). 소비자 상태 확인 한 번을 더한 SQL 2번이 늘지 않는다")
	void summaryQueryCountDoesNotGrow() throws Exception {
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200, "listed");
		UUID small = insertConsumer("active");
		insertOrder(small, 1_200, 1);
		UUID large = insertConsumer("active");
		for (int i = 0; i < 6; i++) {
			insertOrder(large, 1_200L * (i + 1), 4);
		}

		int smallCount = countStatements(() -> assertThat(summary(small).getResponse().getStatus()).isEqualTo(200));
		int largeCount = countStatements(() -> assertThat(summary(large).getResponse().getStatus()).isEqualTo(200));

		// 세는 장치가 실제로 SQL을 세는지도 본다. 소비자 확인 1번 + 집계 1번이다.
		assertThat(smallCount).isEqualTo(2);
		assertThat(largeCount).isEqualTo(smallCount);
	}

	// ===== 도우미 =====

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

	/** 공통 오류 형식 { "error": { code, message, requestId, details } }. */
	private static void assertError(MvcResult result, int status, String code) throws Exception {
		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(status);
		assertThat(result.getResponse().getContentType()).startsWith("application/json");
		String body = body(result);
		assertThat(JsonPath.<Map<String, Object>>read(body, "$")).containsOnlyKeys("error");
		assertThat((String) JsonPath.read(body, "$.error.code")).isEqualTo(code);
		assertThat((String) JsonPath.read(body, "$.error.requestId"))
			.isEqualTo(result.getResponse().getHeader(RequestIdFilter.HEADER));
	}

	private MvcResult summary(UUID consumerId) throws Exception {
		return this.mvc.perform(as(get(SUMMARY), consumerId, AccountRole.CONSUMER)).andReturn();
	}

	/** 새 Idempotency-Key로 주문하고 201 응답 본문을 돌려준다. */
	private String placeOrder(UUID consumerId, String body) throws Exception {
		MvcResult result = this.mvc
			.perform(as(post(VIRTUAL_ORDERS), consumerId, AccountRole.CONSUMER)
				.header(IdempotencyService.HEADER, "order-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andReturn();
		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(201);
		return body(result);
	}

	private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, UUID accountId, AccountRole role) {
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.tokens.issueAccessToken(accountId, role));
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	/** 합계·품목 수를 정해 주문을 DB에 직접 넣는다(품목마다 새 상품, position 0..n-1. 한 주문에 같은 상품은 한 번만 들어간다). */
	private UUID insertOrder(UUID consumerId, long totalAmount, int itemCount) {
		UUID orderId = this.jdbc.queryForObject("""
				insert into "virtualOrder" ("orderNo", "consumerId", "purchasePath", "totalAmount", "payLabel", "createdAt")
				values (?, ?, 'direct', ?, null, ?) returning id""", UUID.class, "test-" + UUID.randomUUID(),
				consumerId, totalAmount, OffsetDateTime.ofInstant(Instant.now(), ZoneOffset.UTC));
		int categoryId = insertCategory();
		for (int position = 0; position < itemCount; position++) {
			UUID itemProduct = insertProduct(categoryId, "보리차", 1_200, "listed");
			this.jdbc.update("""
					insert into "virtualOrderItem" ("virtualOrderId", "productId", quantity, "presentedPrice", "productName",
					  "position")
					values (?, ?, 1, 1200, '보리차', ?)""", orderId, itemProduct, position);
		}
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

	@FunctionalInterface
	private interface ThrowingRunnable {

		void run() throws Exception;

	}

}
