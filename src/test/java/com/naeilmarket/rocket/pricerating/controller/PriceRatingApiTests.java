package com.naeilmarket.rocket.pricerating.controller;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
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
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.common.web.RequestIdFilter;
import com.naeilmarket.rocket.dashboard.MetricsTestData;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * ROC-314: 가상 주문 품목의 가격 평가 저장 {@code POST /api/v1/virtual-orders/{virtualOrderId}/price-ratings}를
 * PostgreSQL 17(Testcontainers)까지 거쳐 확인한다(FR-028, SCR-012, docs/adr/2026-11-12-price-rating.md).
 *
 * <p>
 * TC 시나리오 없음: ROC-314 — 이 API를 다루는 QA TC·{@code .feature}가 아직 없다(qa 저장소 README: Should 기능 FR-028은 4~5주차에
 * 추가). 그래서 bdd-test "시나리오가 없을 때"에 따라 일반 통합 테스트로 쓴다. QA가 시나리오를 추가하면 이 테스트를 {@code .feature}로
 * 옮길지 정한다. 주문 응답의 {@code priceRating}·{@code productType}은 {@code VirtualOrderItemPriceRatingApiTests}가 따로
 * 확인한다.
 *
 * <p>
 * 테스트끼리 같은 DB를 쓰므로 소비자·기업·상품·주문은 테스트마다 새로 만든다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PriceRatingApiTests {

	private static final String VIRTUAL_ORDERS = "/api/v1/virtual-orders";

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

	// ===== 저장 =====

	@Test
	@DisplayName("ROC-314: 테스트 상품의 평가를 저장하면 201 { virtualOrderId, productId, rating, createdAt }이고 DB에 한 행이 생긴다")
	void savesRating() throws Exception {
		Fixture fixture = fixture();

		MvcResult result = rate(fixture.consumerId(), fixture.orderId(), fixture.upcoming().id(), "expensive");

		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(201);
		String body = body(result);
		assertThat(JsonPath.<Map<String, Object>>read(body, "$")).containsOnlyKeys("virtualOrderId", "productId",
				"rating", "createdAt");
		assertThat((String) JsonPath.read(body, "$.virtualOrderId")).isEqualTo(fixture.orderId().toString());
		assertThat((String) JsonPath.read(body, "$.productId")).isEqualTo(fixture.upcoming().id().toString());
		assertThat((String) JsonPath.read(body, "$.rating")).isEqualTo("expensive");
		assertThat(storedRatings(fixture.orderId())).containsExactly("expensive");
		assertThat(Instant.parse(JsonPath.read(body, "$.createdAt"))).isEqualTo(storedCreatedAt(fixture.orderId()));
	}

	@ParameterizedTest(name = "rating={0}")
	@ValueSource(strings = { "expensive", "fair", "cheap" })
	@DisplayName("ROC-314: expensive·fair·cheap 세 값을 모두 저장한다")
	void savesEachAllowedValue(String rating) throws Exception {
		Fixture fixture = fixture();

		MvcResult result = rate(fixture.consumerId(), fixture.orderId(), fixture.upcoming().id(), rating);

		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(201);
		assertThat(storedRatings(fixture.orderId())).containsExactly(rating);
	}

	@Test
	@DisplayName("ROC-314: 같은 상품이 든 다른 주문은 따로 평가할 수 있다(주문과 상품 한 쌍마다 한 번)")
	void sameProductInAnotherOrderCanBeRatedAgain() throws Exception {
		Fixture fixture = fixture();
		UUID secondOrder = placeOrder(fixture.consumerId(), fixture.upcoming().id());

		assertThat(rate(fixture.consumerId(), fixture.orderId(), fixture.upcoming().id(), "cheap").getResponse()
			.getStatus()).isEqualTo(201);
		assertThat(rate(fixture.consumerId(), secondOrder, fixture.upcoming().id(), "expensive").getResponse()
			.getStatus()).isEqualTo(201);

		assertThat(storedRatings(fixture.orderId())).containsExactly("cheap");
		assertThat(storedRatings(secondOrder)).containsExactly("expensive");
	}

	@Test
	@DisplayName("ROC-314: 평가는 행동 이벤트로 기록하지 않는다(behaviorEvent에는 주문의 구매 이벤트뿐)")
	void doesNotRecordBehaviorEvent() throws Exception {
		Fixture fixture = fixture();
		long before = eventCount(fixture.consumerId());
		// 주문 품목 둘에 대한 virtual_purchase 두 건뿐이다.
		assertThat(before).isEqualTo(2);

		MvcResult result = rate(fixture.consumerId(), fixture.orderId(), fixture.upcoming().id(), "fair");

		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(201);
		assertThat(eventCount(fixture.consumerId())).isEqualTo(before);
		assertThat(this.jdbc.queryForObject("""
				select count(*) from "behaviorEvent" where "consumerId" = ? and "eventType" <> 'virtual_purchase'
				""", Long.class, fixture.consumerId())).isZero();
	}

	@Test
	@DisplayName("ROC-314: 진열에서 내려간(hidden) 상품이라도 주문 품목이면 평가할 수 있다")
	void hiddenProductCanBeRated() throws Exception {
		Fixture fixture = fixture();
		this.data.hide(fixture.upcoming(), Instant.now());

		MvcResult result = rate(fixture.consumerId(), fixture.orderId(), fixture.upcoming().id(), "fair");

		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(201);
		assertThat(storedRatings(fixture.orderId())).containsExactly("fair");
	}

	@Test
	@DisplayName("ROC-314: 경로 주문 ID와 본문 productId는 대문자 uuid도 받는다")
	void acceptsUpperCaseUuid() throws Exception {
		Fixture fixture = fixture();

		MvcResult result = rawRate(fixture.consumerId(), fixture.orderId().toString().toUpperCase(),
				json(fixture.upcoming().id().toString().toUpperCase(), "fair"));

		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(201);
		assertThat(storedRatings(fixture.orderId())).containsExactly("fair");
		// 응답의 ID는 소문자 uuid다.
		assertThat((String) JsonPath.read(body(result), "$.productId")).isEqualTo(fixture.upcoming().id().toString());
	}

	// ===== 두 번째 제출 =====

	@ParameterizedTest(name = "두 번째 값={0}")
	@ValueSource(strings = { "expensive", "cheap" })
	@DisplayName("ROC-314: 두 번째 제출은 값이 같든 다르든 409 PRICE_RATING_ALREADY_SUBMITTED이고 details.rating은 처음 저장한 값이다")
	void secondSubmissionIsConflict(String secondRating) throws Exception {
		Fixture fixture = fixture();
		MvcResult first = rate(fixture.consumerId(), fixture.orderId(), fixture.upcoming().id(), "expensive");
		Instant firstCreatedAt = storedCreatedAt(fixture.orderId());

		MvcResult second = rate(fixture.consumerId(), fixture.orderId(), fixture.upcoming().id(), secondRating);

		assertThat(first.getResponse().getStatus()).isEqualTo(201);
		assertError(second, 409, "PRICE_RATING_ALREADY_SUBMITTED");
		assertThat(JsonPath.<Map<String, Object>>read(body(second), "$.error.details")).containsOnlyKeys("rating")
			.containsEntry("rating", "expensive");
		// 처음 값·시각이 그대로다.
		assertThat(storedRatings(fixture.orderId())).containsExactly("expensive");
		assertThat(storedCreatedAt(fixture.orderId())).isEqualTo(firstCreatedAt);
	}

	@Test
	@DisplayName("ROC-314: 같은 Idempotency-Key로 다시 보내도 재생하지 않고 두 번째 제출 규칙대로 409다(이 API는 키를 받지 않는다)")
	void idempotencyKeyIsIgnored() throws Exception {
		Fixture fixture = fixture();

		MvcResult first = rateWithKey(fixture, "k-1");
		MvcResult sameKeyAgain = rateWithKey(fixture, "k-1");

		assertThat(first.getResponse().getStatus()).isEqualTo(201);
		assertError(sameKeyAgain, 409, "PRICE_RATING_ALREADY_SUBMITTED");
	}

	@Test
	@DisplayName("ROC-314: 동시에 여러 번 제출해도 하나만 201로 저장되고 나머지는 409이며 details.rating은 저장된 값이다")
	void concurrentSubmissionsStoreOne() throws Exception {
		Fixture fixture = fixture();
		String[] ratings = { "expensive", "fair", "cheap", "expensive", "fair", "cheap", "expensive", "fair" };
		CountDownLatch ready = new CountDownLatch(ratings.length);
		CountDownLatch go = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(ratings.length);
		try {
			List<Future<MvcResult>> futures = new ArrayList<>();
			for (String rating : ratings) {
				Callable<MvcResult> submit = () -> {
					ready.countDown();
					go.await();
					return rate(fixture.consumerId(), fixture.orderId(), fixture.upcoming().id(), rating);
				};
				futures.add(pool.submit(submit));
			}
			assertThat(ready.await(30, TimeUnit.SECONDS)).isTrue();
			go.countDown();

			List<MvcResult> created = new ArrayList<>();
			List<MvcResult> conflicts = new ArrayList<>();
			for (Future<MvcResult> future : futures) {
				MvcResult result = future.get(60, TimeUnit.SECONDS);
				(result.getResponse().getStatus() == 201 ? created : conflicts).add(result);
			}

			List<String> stored = storedRatings(fixture.orderId());
			assertThat(stored).hasSize(1);
			assertThat(created).hasSize(1);
			assertThat(conflicts).hasSize(ratings.length - 1);
			assertThat((String) JsonPath.read(body(created.get(0)), "$.rating")).isEqualTo(stored.get(0));
			for (MvcResult conflict : conflicts) {
				assertError(conflict, 409, "PRICE_RATING_ALREADY_SUBMITTED");
				assertThat((String) JsonPath.read(body(conflict), "$.error.details.rating")).isEqualTo(stored.get(0));
			}
		}
		finally {
			pool.shutdownNow();
		}
	}

	// ===== 소유·존재 =====

	@Test
	@DisplayName("ROC-314: 다른 소비자의 주문이면 403 FORBIDDEN_ORDER이고 아무것도 저장하지 않으며 details가 비어 있다")
	void otherConsumersOrderIsForbidden() throws Exception {
		Fixture fixture = fixture();
		UUID other = this.data.insertConsumer();

		MvcResult result = rate(other, fixture.orderId(), fixture.upcoming().id(), "cheap");

		assertError(result, 403, "FORBIDDEN_ORDER");
		assertThat(JsonPath.<Map<String, Object>>read(body(result), "$.error.details")).isEmpty();
		assertThat(body(result)).doesNotContain(fixture.upcoming().id().toString());
		assertThat(storedRatings(fixture.orderId())).isEmpty();
	}

	@Test
	@DisplayName("ROC-314: 없는 주문이면 404 ORDER_NOT_FOUND")
	void unknownOrderIsNotFound() throws Exception {
		Fixture fixture = fixture();

		assertError(rate(fixture.consumerId(), UUID.randomUUID(), fixture.upcoming().id(), "cheap"), 404,
				"ORDER_NOT_FOUND");
	}

	@Test
	@DisplayName("ROC-314: 주문에 없는 상품이면 404 ORDER_ITEM_NOT_FOUND(없는 상품 ID도, 다른 주문에 있는 상품도 같다)")
	void productNotInOrderIsNotFound() throws Exception {
		Fixture fixture = fixture();
		TestProduct notOrdered = this.data.insertListedProduct(this.data.insertCompany(), Instant.now());

		assertError(rate(fixture.consumerId(), fixture.orderId(), notOrdered.id(), "cheap"), 404,
				"ORDER_ITEM_NOT_FOUND");
		assertError(rate(fixture.consumerId(), fixture.orderId(), UUID.randomUUID(), "cheap"), 404,
				"ORDER_ITEM_NOT_FOUND");
		assertThat(storedRatings(fixture.orderId())).isEmpty();
	}

	@Test
	@DisplayName("ROC-314: 기존 상품(existing)은 평가할 수 없어 400 PRICE_RATING_NOT_ALLOWED이고 저장하지 않는다")
	void existingProductIsNotAllowed() throws Exception {
		Fixture fixture = fixture();

		MvcResult result = rate(fixture.consumerId(), fixture.orderId(), fixture.existing().id(), "cheap");

		assertError(result, 400, "PRICE_RATING_NOT_ALLOWED");
		assertThat(storedRatings(fixture.orderId())).isEmpty();
	}

	// ===== 입력 오류 =====

	@Test
	@DisplayName("ROC-314: 입력이 여러 곳 틀리면 400 INVALID_INPUT의 details.fields에 틀린 항목을 모두 담는다")
	void collectsAllInvalidFields() throws Exception {
		Fixture fixture = fixture();

		MvcResult result = rawRate(fixture.consumerId(), "not-a-uuid", json("1-1-1-1-1", "Expensive"));

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactlyInAnyOrder("virtualOrderId", "productId", "rating");
		assertThat(storedRatings(fixture.orderId())).isEmpty();
	}

	@ParameterizedTest(name = "본문={0}")
	@ValueSource(strings = { "{}", "null", "[]", "{\"productId\":null,\"rating\":null}",
			"{\"productId\":123,\"rating\":5}", "{\"productId\":\"\",\"rating\":\"\"}" })
	@DisplayName("ROC-314: 본문이 비었거나 productId·rating이 없거나 문자열이 아니면 둘 다 details.fields에 담긴다")
	void missingFields(String content) throws Exception {
		Fixture fixture = fixture();

		MvcResult result = rawRate(fixture.consumerId(), fixture.orderId().toString(), content);

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactlyInAnyOrder("productId", "rating");
	}

	@Test
	@DisplayName("ROC-314: 본문이 없으면 필수 항목이 모두 빠진 것으로 보고 400 INVALID_INPUT(fields productId·rating)")
	void noBody() throws Exception {
		Fixture fixture = fixture();

		MvcResult result = this.mvc
			.perform(as(post(VIRTUAL_ORDERS + "/" + fixture.orderId() + "/price-ratings"), fixture.consumerId()))
			.andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactlyInAnyOrder("productId", "rating");
	}

	@ParameterizedTest(name = "rating={0}")
	@ValueSource(strings = { "Expensive", "FAIR", "very_cheap", "비싸다", " cheap", "price_rating" })
	@DisplayName("ROC-314: rating이 허용 값(expensive·fair·cheap) 밖이면 400 INVALID_INPUT(fields rating)")
	void ratingOutOfRange(String rating) throws Exception {
		Fixture fixture = fixture();

		MvcResult result = rate(fixture.consumerId(), fixture.orderId(), fixture.upcoming().id(), rating);

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactly("rating");
		assertThat(storedRatings(fixture.orderId())).isEmpty();
	}

	@Test
	@DisplayName("ROC-314: JSON이 아닌 본문은 details 없는 400 INVALID_INPUT")
	void malformedJson() throws Exception {
		Fixture fixture = fixture();

		assertError(rawRate(fixture.consumerId(), fixture.orderId().toString(), "{not json"), 400, "INVALID_INPUT");
	}

	@Test
	@DisplayName("ROC-314: JSON이 아닌 본문은 서비스 전에 Spring이 400으로 거절해 소비자 상태(401·403 ACCOUNT_WITHDRAWN)보다 먼저 나간다(역할 403은 그보다 앞)")
	void malformedJsonComesBeforeConsumerState() throws Exception {
		Fixture fixture = fixture();
		UUID withdrawn = this.data.insertWithdrawnConsumer();

		assertError(rawRate(withdrawn, fixture.orderId().toString(), "{not json"), 400, "INVALID_INPUT");
		assertError(rawRate(UUID.randomUUID(), fixture.orderId().toString(), "{not json"), 400, "INVALID_INPUT");
		// 같은 본문이 JSON이면(필드만 틀리면) 소비자 상태가 먼저다.
		assertError(rawRate(withdrawn, fixture.orderId().toString(), "{}"), 403, "ACCOUNT_WITHDRAWN");
		// 역할은 보안 필터가 본문보다 먼저 본다.
		MvcResult company = this.mvc
			.perform(post(VIRTUAL_ORDERS + "/" + fixture.orderId() + "/price-ratings")
				.header(HttpHeaders.AUTHORIZATION,
						"Bearer " + this.tokens.issueAccessToken(UUID.randomUUID(), AccountRole.COMPANY))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{not json"))
			.andReturn();
		assertError(company, 403, "CONSUMER_ONLY");
	}

	// ===== 확인 순서 =====

	@Test
	@DisplayName("ROC-314: 확인 순서: 입력 오류 400 → 없는 주문 404, 남의 주문 403 → 주문에 없는 상품 404 → 기존 상품 400")
	void checkOrder() throws Exception {
		Fixture fixture = fixture();
		UUID other = this.data.insertConsumer();
		TestProduct notOrdered = this.data.insertListedProduct(this.data.insertCompany(), Instant.now());
		TestProduct existingNotOrdered = this.data.insertExistingProduct();

		// 틀린 rating이면 없는 주문이어도 400이다.
		assertError(rate(fixture.consumerId(), UUID.randomUUID(), fixture.upcoming().id(), "nope"), 400,
				"INVALID_INPUT");
		// 남의 주문이면 상품이 주문에 없어도 403이다.
		assertError(rate(other, fixture.orderId(), notOrdered.id(), "cheap"), 403, "FORBIDDEN_ORDER");
		// 기존 상품이어도 주문에 없으면 품목이 아니라 404다.
		assertError(rate(fixture.consumerId(), fixture.orderId(), existingNotOrdered.id(), "cheap"), 404,
				"ORDER_ITEM_NOT_FOUND");
		assertError(rate(fixture.consumerId(), fixture.orderId(), fixture.existing().id(), "cheap"), 400,
				"PRICE_RATING_NOT_ALLOWED");
	}

	// ===== 역할·계정 =====

	@Test
	@DisplayName("ROC-314: 기업·운영자 토큰은 403 CONSUMER_ONLY이고 아무것도 저장하지 않는다")
	void companyAndOperatorAreForbidden() throws Exception {
		Fixture fixture = fixture();
		for (AccountRole role : List.of(AccountRole.COMPANY, AccountRole.OPERATOR)) {
			MvcResult result = this.mvc
				.perform(post(VIRTUAL_ORDERS + "/" + fixture.orderId() + "/price-ratings")
					.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.tokens.issueAccessToken(UUID.randomUUID(), role))
					.contentType(MediaType.APPLICATION_JSON)
					.content(json(fixture.upcoming().id().toString(), "fair")))
				.andReturn();

			assertError(result, 403, "CONSUMER_ONLY");
		}
		assertThat(storedRatings(fixture.orderId())).isEmpty();
	}

	@Test
	@DisplayName("ROC-314: 토큰이 없으면 401 UNAUTHORIZED")
	void withoutTokenIsUnauthorized() throws Exception {
		Fixture fixture = fixture();

		MvcResult result = this.mvc
			.perform(post(VIRTUAL_ORDERS + "/" + fixture.orderId() + "/price-ratings")
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(fixture.upcoming().id().toString(), "fair")))
			.andReturn();

		assertError(result, 401, "UNAUTHORIZED");
		assertThat(storedRatings(fixture.orderId())).isEmpty();
	}

	@Test
	@DisplayName("ROC-314: 토큰의 소비자 행이 없으면 401 UNAUTHORIZED, 탈퇴한 소비자면 403 ACCOUNT_WITHDRAWN(입력 검사보다 먼저)")
	void consumerStateComesBeforeInput() throws Exception {
		Fixture fixture = fixture();
		UUID withdrawn = this.data.insertWithdrawnConsumer();

		assertError(rate(UUID.randomUUID(), fixture.orderId(), fixture.upcoming().id(), "bad-value"), 401,
				"UNAUTHORIZED");
		assertError(rate(withdrawn, fixture.orderId(), fixture.upcoming().id(), "bad-value"), 403,
				"ACCOUNT_WITHDRAWN");
	}

	// ===== 도우미 =====

	/** 소비자 한 명이 테스트 상품(upcoming)과 기존 상품(existing)을 한 주문으로 산 장면. */
	private Fixture fixture() throws Exception {
		UUID consumerId = this.data.insertConsumer();
		TestProduct upcoming = this.data.insertListedProduct(this.data.insertCompany(), Instant.now());
		TestProduct existing = this.data.insertExistingProduct();
		UUID orderId = placeOrder(consumerId, upcoming.id(), existing.id());
		return new Fixture(consumerId, orderId, upcoming, existing);
	}

	private record Fixture(UUID consumerId, UUID orderId, TestProduct upcoming, TestProduct existing) {
	}

	private UUID placeOrder(UUID consumerId, UUID... productIds) throws Exception {
		StringBuilder items = new StringBuilder();
		for (UUID productId : productIds) {
			if (items.length() > 0) {
				items.append(',');
			}
			items.append("{\"productId\":\"%s\",\"quantity\":1}".formatted(productId));
		}
		MvcResult result = this.mvc
			.perform(as(post(VIRTUAL_ORDERS), consumerId).header(IdempotencyService.HEADER, "order-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"purchasePath\":\"cart\",\"items\":[" + items + "]}"))
			.andReturn();
		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(201);
		return UUID.fromString(JsonPath.read(body(result), "$.id"));
	}

	private MvcResult rate(UUID consumerId, UUID orderId, UUID productId, String rating) throws Exception {
		return rawRate(consumerId, orderId.toString(), json(productId.toString(), rating));
	}

	private MvcResult rateWithKey(Fixture fixture, String idempotencyKey) throws Exception {
		return this.mvc
			.perform(as(post(VIRTUAL_ORDERS + "/" + fixture.orderId() + "/price-ratings"), fixture.consumerId())
				.header(IdempotencyService.HEADER, idempotencyKey)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(fixture.upcoming().id().toString(), "fair")))
			.andReturn();
	}

	private MvcResult rawRate(UUID consumerId, String orderId, String content) throws Exception {
		return this.mvc
			.perform(as(post(VIRTUAL_ORDERS + "/" + orderId + "/price-ratings"), consumerId)
				.contentType(MediaType.APPLICATION_JSON)
				.content(content))
			.andReturn();
	}

	private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, UUID consumerId) {
		return request.header(HttpHeaders.AUTHORIZATION,
				"Bearer " + this.tokens.issueAccessToken(consumerId, AccountRole.CONSUMER));
	}

	private static String json(String productId, String rating) {
		return "{\"productId\":\"%s\",\"rating\":\"%s\"}".formatted(productId, rating);
	}

	private List<String> storedRatings(UUID orderId) {
		return this.jdbc.queryForList("select rating from \"priceRating\" where \"virtualOrderId\" = ?", String.class,
				orderId);
	}

	private Instant storedCreatedAt(UUID orderId) {
		return this.jdbc
			.queryForObject("select \"createdAt\" from \"priceRating\" where \"virtualOrderId\" = ?",
					OffsetDateTime.class, orderId)
			.toInstant();
	}

	private long eventCount(UUID consumerId) {
		return this.jdbc.queryForObject("select count(*) from \"behaviorEvent\" where \"consumerId\" = ?", Long.class,
				consumerId);
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	private static List<String> fieldNames(MvcResult result) throws Exception {
		return JsonPath.read(body(result), "$.error.details.fields[*].field");
	}

	private static void assertError(MvcResult result, int status, String code) throws Exception {
		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(status);
		String requestId = result.getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(requestId).startsWith("req_");
		String body = body(result);
		assertThat((String) JsonPath.read(body, "$.error.code")).isEqualTo(code);
		assertThat((String) JsonPath.read(body, "$.error.message")).isEqualTo(ErrorCode.valueOf(code).message());
		assertThat((String) JsonPath.read(body, "$.error.requestId")).isEqualTo(requestId);
	}

}
