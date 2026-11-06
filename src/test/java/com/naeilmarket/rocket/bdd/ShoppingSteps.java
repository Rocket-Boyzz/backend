package com.naeilmarket.rocket.bdd;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import org.testcontainers.postgresql.PostgreSQLContainer;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.support.OutboundSocketWrites;
import com.naeilmarket.rocket.support.OutboundSocketWrites.SocketWrite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 장보기(상품 목록·상세)와 가상 구매·주문 내역(features/shopping.feature) 문장의 연결 코드.
 *
 * <ul>
 * <li>장보기 상품: D1은 {@link ProductRegisterSteps}가 준비한 등록 건이다.</li>
 * <li>가상 구매: 문장의 상품 이름(A)·소비자 이름(C1)은 시나리오 안에서만 쓰는 별칭이다. 실제 행은 시나리오마다 새로 넣고,
 * 확인은 그 시나리오의 소비자 ID로 좁힌다.</li>
 * <li>주문 내역(TC-SHOP-012, ROC-128): 주문 별칭(O1·O2)의 주문은 그 소비자 토큰으로 가상 주문 API를 불러 만든다.</li>
 * </ul>
 */
public class ShoppingSteps {

	private static final String PRODUCTS = "/api/v1/products";

	private static final String VIRTUAL_ORDERS = "/api/v1/virtual-orders";

	/**
	 * "소비자 C2의 가상 주문 O2가 있고"가 주문하는 상품. 문장에 상품이 없어 shopping.feature 배경의 "진열 중인 상품 A"를 쓴다.
	 */
	private static final String ORDERED_PRODUCT = "A";

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private PostgreSQLContainer postgres;

	@Autowired
	private ProductRegisterSteps productRegister;

	/** "응답 상태 코드는 ~다"는 {@link ResponseSteps}가 정의한다. 상세 주소 응답을 거기에 맡긴다. */
	@Autowired
	private ResponseSteps response;

	private List<Map<String, Object>> listedItems;

	private final Map<String, UUID> products = new HashMap<>();

	private final Map<String, UUID> consumers = new HashMap<>();

	/** 마지막으로 주문한 소비자의 별칭과 그 응답. */
	private String orderingConsumer;

	private MvcResult orderResult;

	/** 주문 요청을 처리하는 동안 서버가 DB 말고 바깥으로 보낸 소켓 송신. */
	private List<SocketWrite> outboundWrites;

	/** 주문 별칭(O1·O2)과 그 주문의 응답 값. */
	private final Map<String, PlacedOrder> orders = new HashMap<>();

	/** 주문 상세 요청의 응답. */
	private MvcResult lookupResult;

	/** 주문 목록의 모든 페이지에서 읽은 주문 ID(응답 순서). */
	private List<String> listedOrderIds;

	/** 다른 시나리오·테스트의 상품도 함께 있으므로 nextCursor를 따라 마지막 페이지까지 읽는다. */
	@When("소비자가 장보기 목록을 조회하면")
	public void consumerListsProducts() throws Exception {
		List<Map<String, Object>> items = new ArrayList<>();
		String cursor = null;
		do {
			MockHttpServletRequestBuilder request = asConsumer(get(PRODUCTS).param("size", "100"));
			if (cursor != null) {
				request.param("cursor", cursor);
			}
			MvcResult page = this.mvc.perform(request).andReturn();
			assertThat(page.getResponse().getStatus()).as("장보기 목록 조회").isEqualTo(200);
			String body = page.getResponse().getContentAsString(StandardCharsets.UTF_8);
			items.addAll(JsonPath.read(body, "$.items"));
			cursor = JsonPath.read(body, "$.nextCursor");
		}
		while (cursor != null);
		this.listedItems = items;
	}

	/**
	 * D1의 상품: 승인됐으면 D1의 진열 상품 ID, 승인 전이면 D1에 저장한 상품명으로 찾는다(승인 전에는 {@code product} 행이 없다).
	 */
	@Then("D1의 상품은 목록에 {word}")
	public void d1ProductInList(String presence) {
		UUID productId = this.productRegister.d1ProductId();
		String name = this.productRegister.d1ProductName();
		List<Map<String, Object>> d1Items = this.listedItems.stream()
			.filter((item) -> name.equals(item.get("name"))
					|| (productId != null && productId.toString().equals(item.get("id")))
					|| this.productRegister.d1DraftId().toString().equals(item.get("id")))
			.toList();
		switch (presence) {
			case "있다" -> {
				assertThat(productId).as("승인된 D1의 진열 상품 ID").isNotNull();
				assertThat(d1Items).hasSize(1);
				assertThat(d1Items.get(0)).containsEntry("id", productId.toString()).containsEntry("name", name);
			}
			case "없다" -> assertThat(d1Items).isEmpty();
			default -> throw new IllegalArgumentException("지원하지 않는 노출 값: " + presence);
		}
	}

	/**
	 * D1의 상세 주소. 승인 전 D1에는 진열 상품 ID가 없어 등록 건 ID로 상세 주소를 만든다.
	 */
	@When("소비자가 D1 상품의 상세 주소로 직접 들어가면")
	public void consumerOpensD1Detail() throws Exception {
		UUID productId = this.productRegister.d1ProductId();
		UUID id = (productId != null) ? productId : this.productRegister.d1DraftId();
		this.response.remember(this.mvc.perform(asConsumer(get(PRODUCTS + "/" + id))).andReturn());
	}

	@Given("진열 중인 상품 {word}의 가격은 {amount}원이다")
	public void listedProductWithPrice(String product, int price) {
		this.products.put(product, insertListedProduct("상품 " + product, price));
	}

	/**
	 * 앞 문장(예: 그 소비자의 주문이 있고)이 이미 만든 소비자면 같은 계정으로 로그인한다.
	 */
	@Given("소비자 {word}이 로그인해 있고")
	public void consumerLoggedIn(String consumer) {
		this.consumers.computeIfAbsent(consumer, (alias) -> insertActiveConsumer());
	}

	@Given("소비자 {word}의 가상 주문 {word}가 있고")
	public void consumerHasOrder(String consumer, String order) throws Exception {
		this.orders.put(order, placeOrder(consumer, ORDERED_PRODUCT));
	}

	@Given("소비자 {word}의 가상 주문 {word}과 소비자 {word}의 가상 주문 {word}가 있고")
	public void consumersHaveOrders(String firstConsumer, String firstOrder, String secondConsumer, String secondOrder)
			throws Exception {
		consumerHasOrder(firstConsumer, firstOrder);
		consumerHasOrder(secondConsumer, secondOrder);
	}

	@When("{word}이 주문 {word}의 상세를 요청하면")
	public void requestOrderDetail(String consumer, String order) throws Exception {
		this.lookupResult = this.mvc
			.perform(get(VIRTUAL_ORDERS + "/" + this.orders.get(order).id())
				.header(HttpHeaders.AUTHORIZATION, bearer(consumer)))
			.andReturn();
	}

	/** 목록이 여러 페이지여도 빠짐없이 보도록 nextCursor를 따라 마지막 페이지까지 읽는다. */
	@When("{word}이 주문 목록을 조회하면")
	public void listOrders(String consumer) throws Exception {
		List<String> ids = new ArrayList<>();
		String cursor = null;
		do {
			MockHttpServletRequestBuilder request = get(VIRTUAL_ORDERS).header(HttpHeaders.AUTHORIZATION,
					bearer(consumer));
			if (cursor != null) {
				request.param("cursor", cursor);
			}
			MvcResult page = this.mvc.perform(request).andReturn();
			assertThat(page.getResponse().getStatus()).as(body(page)).isEqualTo(200);
			ids.addAll(JsonPath.read(body(page), "$.items[*].id"));
			cursor = JsonPath.read(body(page), "$.nextCursor");
		}
		while (cursor != null);
		this.listedOrderIds = ids;
	}

	/**
	 * 주문 상세 전용: "{word}이 주문 {word}의 상세를 요청하면"의 응답만 본다. 다른 요청의 거부에는 쓰지 않는다. 다른 소비자의 주문은
	 * API 명세서 §8대로 403 FORBIDDEN_ORDER로 거부한다.
	 */
	@Then("요청은 거부된다")
	public void requestRejected() throws Exception {
		assertThat(this.lookupResult.getResponse().getStatus()).as(body(this.lookupResult)).isEqualTo(403);
		assertThat((String) JsonPath.read(body(this.lookupResult), "$.error.code")).isEqualTo("FORBIDDEN_ORDER");
	}

	/**
	 * 응답 JSON의 모든 키와 값을 훑어, 그 주문의 주문 ID·주문번호·상품 ID·상품명·가격·수량이 값으로 없고 항목 필드 이름도 없는지 본다.
	 * 문자열 포함으로 보지 않는 이유: requestId 같은 임의 문자열에 숫자가 우연히 들어갈 수 있다.
	 */
	@Then("응답에 주문 {word}의 상품·가격·수량이 없다")
	public void responseHasNoOrderContent(String order) throws Exception {
		PlacedOrder placed = this.orders.get(order);
		Object json = JsonPath.parse(body(this.lookupResult)).json();
		List<String> keys = new ArrayList<>();
		List<Object> values = new ArrayList<>();
		collect(json, keys, values);
		assertThat(keys).doesNotContain("items", "productId", "productName", "presentedPrice", "quantity", "orderNo");
		assertThat(values).doesNotContain(placed.id(), placed.orderNo(), placed.productId(), placed.productName(),
				placed.price(), placed.quantity());
	}

	@Then("목록에는 {word}만 있다")
	public void onlyOrderInList(String order) {
		assertThat(this.listedOrderIds).containsExactly(this.orders.get(order).id());
	}

	@When("{word}이 상품 {word}를 {int}개 바로 구매하면")
	public void buyDirectly(String consumer, String product, int quantity) throws Exception {
		String body = """
				{"purchasePath":"direct","items":[{"productId":"%s","quantity":%d}]}"""
			.formatted(productId(product), quantity);
		// 가상 주문은 Idempotency-Key가 필수다(ROC-126). 브라우저처럼 주문마다 새 키를 보낸다.
		MockHttpServletRequestBuilder request = post(VIRTUAL_ORDERS).header(HttpHeaders.AUTHORIZATION, bearer(consumer))
			.header(IdempotencyService.HEADER, "order-" + UUID.randomUUID())
			.contentType(MediaType.APPLICATION_JSON)
			.content(body);
		this.orderingConsumer = consumer;
		// 요청 전후로 모든 스레드의 송신을 기록한다. 요청이 실패해도 기록은 멈추고, 멈추다 난 오류가 요청 오류를 가리지 않게 한다.
		OutboundSocketWrites recorder = OutboundSocketWrites.start(dbEndpoint());
		try {
			this.orderResult = this.mvc.perform(request).andReturn();
		}
		catch (Exception ex) {
			try {
				recorder.stop();
			}
			catch (IOException stopFailure) {
				ex.addSuppressed(stopFailure);
			}
			throw ex;
		}
		this.outboundWrites = recorder.stop();
	}

	@Then("가상 주문이 {int}건 만들어지고 주문 항목에 상품 {word}, {amount}원, 수량 {int}가 저장된다")
	public void orderSaved(int orderCount, String product, int price, int quantity) throws Exception {
		assertThat(this.orderResult.getResponse().getStatus()).as(body(this.orderResult)).isEqualTo(201);
		UUID consumerId = this.consumers.get(this.orderingConsumer);
		List<UUID> orderIds = this.jdbc.queryForList("select id from \"virtualOrder\" where \"consumerId\" = ?",
				UUID.class, consumerId);
		assertThat(orderIds).hasSize(orderCount);
		List<Map<String, Object>> items = this.jdbc.queryForList("""
				select "productId", "presentedPrice", quantity from "virtualOrderItem" where "virtualOrderId" = ?""",
				orderIds.get(0));
		assertThat(items)
			.containsExactly(Map.of("productId", productId(product), "presentedPrice", price, "quantity", quantity));
	}

	/**
	 * 결제 연동 코드가 없다는 사실에 기대지 않고, 주문 요청 전후로 어느 스레드에서든 DB 말고 바깥으로 나간 송신이 실제로
	 * 없었는지 본다. 결제 요청이든 아니든 바깥 송신은 모두 센다. 송신 수는 요청 수와 같지 않아서 0건만 확인할 수 있으므로
	 * 값을 매개변수로 받지 않는다.
	 */
	@Then("외부 결제 요청은 0건이다")
	public void noOutboundRequest() {
		assertThat(this.outboundWrites).as("주문 처리 중 DB 말고 바깥으로 보낸 소켓 송신").isEmpty();
	}

	private MockHttpServletRequestBuilder asConsumer(MockHttpServletRequestBuilder request) {
		return request.header(HttpHeaders.AUTHORIZATION,
				"Bearer " + this.tokens.issueAccessToken(UUID.randomUUID(), AccountRole.CONSUMER));
	}

	/**
	 * 그 소비자(없으면 새로 만든다)로 별칭의 상품을 2개 주문하고 주문 응답 값을 돌려준다.
	 */
	private PlacedOrder placeOrder(String consumer, String product) throws Exception {
		assertThat(this.products).as("주문할 상품 " + product + "이 시나리오에 준비돼 있다").containsKey(product);
		consumerLoggedIn(consumer);
		int quantity = 2;
		MvcResult placed = this.mvc.perform(post(VIRTUAL_ORDERS).header(HttpHeaders.AUTHORIZATION, bearer(consumer))
			.header(IdempotencyService.HEADER, "order-" + UUID.randomUUID())
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"purchasePath":"direct","items":[{"productId":"%s","quantity":%d}]}"""
				.formatted(productId(product), quantity)))
			.andReturn();
		assertThat(placed.getResponse().getStatus()).as(body(placed)).isEqualTo(201);
		String json = body(placed);
		return new PlacedOrder(JsonPath.read(json, "$.id"), JsonPath.read(json, "$.orderNo"),
				productId(product).toString(), JsonPath.read(json, "$.items[0].productName"),
				JsonPath.read(json, "$.items[0].presentedPrice"), quantity);
	}

	private static void collect(Object node, List<String> keys, List<Object> values) {
		if (node instanceof Map<?, ?> map) {
			map.forEach((key, value) -> {
				keys.add(String.valueOf(key));
				collect(value, keys, values);
			});
		}
		else if (node instanceof List<?> list) {
			list.forEach((value) -> collect(value, keys, values));
		}
		else {
			values.add(node);
		}
	}

	private InetSocketAddress dbEndpoint() {
		return new InetSocketAddress(this.postgres.getHost(), this.postgres.getMappedPort(5432));
	}

	private UUID productId(String product) {
		return this.products.get(product);
	}

	private String bearer(String consumer) {
		return "Bearer " + this.tokens.issueAccessToken(this.consumers.get(consumer), AccountRole.CONSUMER);
	}

	private UUID insertActiveConsumer() {
		return this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender, status)
				values (?, '20대', '여', 'active') returning id""",
				UUID.class, "소비자-" + UUID.randomUUID());
	}

	/** 대분류 카테고리와 이미지를 새로 넣고 그 아래 진열 중인 기존 상품(existing, 기업 없음) 한 행을 넣는다. */
	private UUID insertListedProduct(String name, int price) {
		Integer categoryId = this.jdbc.queryForObject("insert into category (depth, name, \"naverCategoryCode\") values (1, ?, 'T-' || gen_random_uuid()) returning id",
				Integer.class, "카테고리-" + UUID.randomUUID());
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1) returning id""", UUID.class,
				"test/" + UUID.randomUUID() + ".png");
		return this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", name, price, "unitLabel", description,
				  "mainProductImageId", status)
				values ('existing', ?, ?, ?, '1개', '상품 설명', ?, 'listed') returning id""", UUID.class, categoryId,
				name, price, imageId);
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	/** 준비한 주문의 응답 값. 거부 응답에 이 값이 새지 않았는지 확인할 때 쓴다. */
	private record PlacedOrder(String id, String orderNo, String productId, String productName, int price,
			int quantity) {
	}

}
