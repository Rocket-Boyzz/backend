package com.naeilmarket.rocket.bdd;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.event.entity.BehaviorEventType;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 행동 이벤트 수집의 연결 코드. 준비(소비자·상품 행, 요청)와 확인(응답·저장된 행)만 한다.
 * features/event.feature의 문장과, features/product-register.feature에서 등록 건 D1에 이벤트를 보내는 문장(TC-REG-007)을
 * 둔다. D1은 {@link ProductRegisterSteps}가 준비하고, 여기서는 주입받아 D1의 id만 읽는다.
 * 소비자 C1·상품 A·이벤트 id는 시나리오마다 새로 만들어 다른 테스트 데이터와 섞이지 않게 한다.
 * <p>
 * 가상 구매는 POST /events가 받지 않고(400) 가상 주문 API가 주문 저장과 같은 트랜잭션에서 기록한다(공통 ADR-028, ROC-117).
 * 그래서 TC-EVT-001의 "가상 구매 이벤트를 보내면"은 가상 주문 요청으로 보내고(QA 확인 이슈 backend #58), 그 시나리오의
 * "저장된 이벤트"는 그 주문으로 기록된 구매 이벤트다. TC-EVT-003의 같은 Idempotency-Key 재요청도 같은 C1·상품 A로 가상 주문을
 * 두 번 보내고, 두 번째 응답(재생 201)을 마지막 응답으로 확인한다(ROC-126).
 */
public class EventSteps {

	private static final String EVENTS = "/api/v1/events";

	private static final String VIRTUAL_ORDERS = "/api/v1/virtual-orders";

	private static final String OCCURRED_AT = "2026-10-20T05:58:10Z";

	/** D1에 보내는 이벤트의 제시 가격. 문장에 가격이 없고, 승인 전 상품 이벤트는 가격과 관계없이 거부된다. */
	private static final int D1_PRESENTED_PRICE = 2_900;

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	private final ProductRegisterSteps productRegister;

	private UUID consumerId;

	private UUID productId;

	private int presentedPrice;

	/** 마지막으로 POST /events로 보낸 이벤트의 id("그 이벤트 ID", "저장된 이벤트"). */
	private UUID lastEventId;

	/** 이 시나리오에서 받은 응답(보낸 순서). 가상 구매로 보낸 가상 주문의 응답도 담는다. */
	private final List<MvcResult> responses = new ArrayList<>();

	/** 가상 구매로 보낸 가상 주문의 응답. 보내지 않았으면 null. */
	private MvcResult orderResult;

	/** 문장에서 이름(E1 등)으로 가리킨 이벤트의 처음 보낸 값. */
	private final Map<String, Map<String, Object>> namedEvents = new HashMap<>();

	/** 문장에서 이름(K1 등)으로 가리킨 Idempotency-Key로 처음 보낸 가상 주문. */
	private final Map<String, SentOrder> namedOrders = new HashMap<>();

	public EventSteps(ProductRegisterSteps productRegister) {
		this.productRegister = productRegister;
	}

	/**
	 * 예: "20대 여성 소비자 C1이 로그인해 있고". 연령대는 그대로("20대"·"50대+"), 성별은 저장 값("여"·"남")으로 받는다.
	 */
	@Given("^(\\d+대\\+?) (여|남)성 소비자 C1이 로그인해 있고$")
	public void consumerLoggedIn(String ageGroup, String gender) {
		this.consumerId = this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender) values (?, ?, ?) returning id
				""", UUID.class, "C1-" + UUID.randomUUID().toString().substring(0, 8), ageGroup, gender);
	}

	/**
	 * 예: "진열 중인 상품 A의 제시 가격은 3,000원이다". 가격의 천 단위 쉼표는 떼고 읽는다.
	 */
	@Given("^진열 중인 상품 A의 제시 가격은 ([\\d,]+)원이다$")
	public void listedProduct(String price) {
		this.presentedPrice = Integer.parseInt(price.replace(",", ""));
		int categoryId = this.jdbc.queryForObject("insert into category (depth, name, \"naverCategoryCode\") values (1, ?, 'T-' || gen_random_uuid()) returning id",
				Integer.class, "카테고리-" + UUID.randomUUID());
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1) returning id
				""", UUID.class, "test/" + UUID.randomUUID() + ".png");
		this.productId = this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", name, price, "unitLabel", description,
				  "mainProductImageId", status)
				values ('existing', ?, '상품 A', ?, '1개', '설명', ?, 'listed') returning id
				""", UUID.class, categoryId, this.presentedPrice, imageId);
	}

	/**
	 * 예: "C1이 상품 A에서 장바구니 담기 이벤트를 보내면". 행동은 Examples의 이름 그대로 받는다. 상세 조회·장바구니 담기는
	 * POST /events로 이벤트 한 건을 보내고, 가상 구매는 상품 A 1개를 바로 구매하는 가상 주문을 보낸다(클래스 설명 참고).
	 */
	@When("C1이 상품 A에서 {} 이벤트를 보내면")
	public void sendBehavior(String behavior) throws Exception {
		switch (behavior) {
			case "상세 조회" -> send(List.of(eventOf(BehaviorEventType.PRODUCT_VIEW)));
			case "장바구니 담기" -> send(List.of(eventOf(BehaviorEventType.CART_ADD)));
			case "가상 구매" -> orderOneOfProductA();
			default -> throw new IllegalArgumentException("지원하지 않는 행동: " + behavior);
		}
	}

	@Given("C1이 이벤트 ID {word}로 상품 A 상세 조회 이벤트를 보냈고")
	public void sentNamedView(String name) throws Exception {
		Map<String, Object> event = productViewEvent();
		this.namedEvents.put(name, event);
		send(List.of(event));
		assertThat(lastResponse().getResponse().getStatus()).isEqualTo(202);
	}

	@When("C1이 연령대를 {word}, 성별을 {word}으로 적어 상품 A 상세 조회 이벤트를 보내면")
	public void sendViewWithClientProfile(String ageGroup, String gender) throws Exception {
		Map<String, Object> event = productViewEvent();
		event.put("ageGroup", ageGroup);
		event.put("gender", gender);
		send(List.of(event));
	}

	/** 같은 이벤트를 요청 하나에 한 건씩 담아 times번 보낸다. */
	@When("C1이 이벤트 ID가 같은 상품 A 상세 조회 이벤트를 {int}번 보내면")
	public void sendSameViewTimes(int times) throws Exception {
		Map<String, Object> event = productViewEvent();
		for (int i = 0; i < times; i++) {
			send(List.of(event));
		}
	}

	@When("C1이 같은 이벤트 ID를 두 번 담은 이벤트 묶음을 한 번 보내면")
	public void sendBatchWithRepeatedId() throws Exception {
		Map<String, Object> event = productViewEvent();
		send(List.of(event, event));
	}

	@When("C1이 이벤트 ID {word}로 발생 시각만 다른 이벤트를 다시 보내면")
	public void resendWithOtherOccurredAt(String name) throws Exception {
		Map<String, Object> event = new LinkedHashMap<>(this.namedEvents.get(name));
		Instant first = Instant.parse((String) event.get("occurredAt"));
		event.put("occurredAt", first.plusSeconds(3600).toString());
		send(List.of(event));
	}

	/**
	 * 예: "C1이 Idempotency-Key K1로 상품 A를 2개 바로 구매했고". 키 이름(K1)은 시나리오 안의 별칭이고, 실제 키는 브라우저처럼
	 * 새로 만든다. 다시 보낼 때 같은 키·같은 본문을 쓰도록 둘을 이름으로 남긴다.
	 */
	@Given("C1이 Idempotency-Key {word}로 상품 A를 {int}개 바로 구매했고")
	public void orderedWithNamedKey(String keyName, int quantity) throws Exception {
		SentOrder order = new SentOrder("order-" + UUID.randomUUID(), directOrderOfProductA(quantity));
		this.namedOrders.put(keyName, order);
		sendOrder(order);
		assertThat(this.orderResult.getResponse().getStatus()).as(body(this.orderResult)).isEqualTo(201);
	}

	/** 같은 키로 처음과 같은 본문을 다시 보낸다(응답을 못 받은 브라우저의 재전송). */
	@When("C1이 같은 Idempotency-Key {word}로 다시 구매를 요청하면")
	public void reorderWithSameKey(String keyName) throws Exception {
		sendOrder(this.namedOrders.get(keyName));
	}

	/** 다시 보낸 요청도 받아들여졌는지(재생 201) 본 뒤, 이 시나리오의 소비자 C1이 가진 가상 주문 행을 센다. */
	@Then("C1의 가상 주문은 {int}건이다")
	public void orderCountOfConsumer(int expected) throws Exception {
		assertLastAccepted();
		assertThat(this.jdbc.queryForObject("select count(*) from \"virtualOrder\" where \"consumerId\" = ?",
				Integer.class, this.consumerId))
			.isEqualTo(expected);
	}

	/**
	 * 승인 전에는 product 행이 없어 소비자 화면도 D1의 상품 id를 알 수 없다. 그래서 D1을 가리킬 수 있는 등록 건 id를 productId로
	 * 보낸다. 이 문장에는 소비자 C1이 없어 소비자를 새로 만든다.
	 */
	@When("소비자가 D1 상품의 상세 조회 이벤트를 보내면")
	public void consumerSendsViewOfD1() throws Exception {
		this.consumerId = this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender) values (?, '20대', '여') returning id
				""", UUID.class, "소비자-" + UUID.randomUUID().toString().substring(0, 8));
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("id", UUID.randomUUID().toString());
		event.put("eventType", "product_view");
		event.put("productId", this.productRegister.d1DraftId().toString());
		event.put("presentedPrice", D1_PRESENTED_PRICE);
		event.put("occurredAt", OCCURRED_AT);
		send(List.of(event));
	}

	/**
	 * 승인 전 상품에는 product 행이 없어 "없는 상품" 규칙으로 400 {@code INVALID_EVENT}가 되고, 보낸 이벤트 id가
	 * {@code details.eventIds}에 담긴다(ROC-115). 요청이 인증 실패 등 다른 이유로 거부돼도 0건이 되므로 응답을 함께 확인한다.
	 * 저장 건수는 보낸 이벤트 id로 센다.
	 */
	@Then("D1 상품으로 저장된 이벤트는 {int}건이다")
	public void savedEventsOfD1(int expected) throws Exception {
		MvcResult response = lastResponse();
		assertThat(response.getResponse().getStatus()).isEqualTo(400);
		assertThat((String) JsonPath.read(response.getResponse().getContentAsString(), "$.error.code"))
			.isEqualTo("INVALID_EVENT");
		assertThat(idsIn(response, "$.error.details.eventIds")).containsExactly(this.lastEventId.toString());
		assertThat(this.jdbc.queryForObject("select count(*) from \"behaviorEvent\" where id = ?", Integer.class,
				this.lastEventId))
			.isEqualTo(expected);
	}

	/**
	 * 예: "저장된 cart_add 이벤트는 1건이다". 이 시나리오의 소비자 C1·상품 A로 저장된 그 종류의 이벤트를 센다. 모르는 종류면
	 * 0건으로 통과하지 않게 실패한다.
	 */
	@Then("저장된 {word} 이벤트는 {int}건이다")
	public void savedCountOfType(String eventType, int expected) throws Exception {
		BehaviorEventType type = BehaviorEventType.fromCode(eventType)
			.orElseThrow(() -> new IllegalArgumentException("모르는 이벤트 종류: " + eventType));
		assertLastAccepted();
		assertThat(this.jdbc.queryForObject("""
				select count(*) from "behaviorEvent" where "consumerId" = ? and "productId" = ? and "eventType" = ?
				""", Integer.class, this.consumerId, this.productId, type.code()))
			.isEqualTo(expected);
	}

	/**
	 * 여섯 값이 모두 있는지(null이 아닌지) 보고, 테스트가 아는 값은 맞는지도 본다. 이벤트 ID는 "저장된 이벤트"의 id, 소비자는
	 * C1, 상품은 A, 제시 가격은 Background의 가격, 발생 시각은 보낸 값(가상 구매는 주문 시각, ADR-028)이다. 수신 시각은 서버
	 * 시각이라 있는지만 본다.
	 */
	@Then("저장된 이벤트에 이벤트 ID, 소비자 ID, 상품 ID, 제시 가격, 발생 시각, 수신 시각이 모두 있다")
	public void savedCommonAttributes() throws Exception {
		assertLastAccepted();
		UUID eventId = storedEventId();
		Map<String, Object> row = this.jdbc.queryForMap("""
				select id, "consumerId", "productId", "presentedPrice", "occurredAt", "receivedAt"
				from "behaviorEvent" where id = ?
				""", eventId);
		assertThat(row.values()).hasSize(6).doesNotContainNull();
		assertThat(row).containsEntry("id", eventId)
			.containsEntry("consumerId", this.consumerId)
			.containsEntry("productId", this.productId)
			.containsEntry("presentedPrice", this.presentedPrice);
		OffsetDateTime occurredAt = this.jdbc.queryForObject(
				"select \"occurredAt\" from \"behaviorEvent\" where id = ?", OffsetDateTime.class, eventId);
		assertThat(occurredAt.toInstant()).isEqualTo(sentOccurredAt());
	}

	@Then("저장된 이벤트의 연령대는 {word}이고 성별은 {word}다")
	public void savedProfile(String ageGroup, String gender) throws Exception {
		assertLastAccepted();
		Map<String, Object> row = this.jdbc.queryForMap(
				"select \"consumerId\", \"ageGroup\", gender from \"behaviorEvent\" where id = ?", storedEventId());
		assertThat(row).containsEntry("consumerId", this.consumerId)
			.containsEntry("ageGroup", ageGroup)
			.containsEntry("gender", gender);
	}

	@Then("그 이벤트 ID로 저장된 이벤트는 {int}건이다")
	public void savedCountOfLastId(int expected) {
		assertThat(this.jdbc.queryForObject("select count(*) from \"behaviorEvent\" where id = ?", Integer.class,
				this.lastEventId))
			.isEqualTo(expected);
	}

	/** 이 시나리오의 모든 응답(모두 202)에서 duplicates 개수를 더한다. */
	@Then("응답의 중복 건수 합계는 {int}다")
	public void duplicatesTotal(int expected) throws Exception {
		int total = 0;
		for (MvcResult response : this.responses) {
			assertThat(response.getResponse().getStatus()).isEqualTo(202);
			total += idsIn(response, "$.duplicates").size();
		}
		assertThat(total).isEqualTo(expected);
	}

	@Then("응답의 저장 건수는 {int}이고 중복 건수는 {int}이다")
	public void savedAndDuplicates(int saved, int duplicates) throws Exception {
		MvcResult response = lastResponse();
		assertThat(response.getResponse().getStatus()).isEqualTo(202);
		assertThat(idsIn(response, "$.saved")).hasSize(saved);
		assertThat(idsIn(response, "$.duplicates")).hasSize(duplicates);
	}

	/** 다시 보낸 요청은 202이고 그 이벤트를 duplicates로 돌려주며, 저장된 발생 시각은 처음 값이다(ADR-026). */
	@Then("이벤트 ID {word}의 발생 시각은 처음 보낸 값이다")
	public void occurredAtUnchanged(String name) throws Exception {
		Map<String, Object> first = this.namedEvents.get(name);
		MvcResult resent = lastResponse();
		assertThat(resent.getResponse().getStatus()).isEqualTo(202);
		assertThat(idsIn(resent, "$.duplicates")).containsExactly((String) first.get("id"));
		OffsetDateTime stored = this.jdbc.queryForObject(
				"select \"occurredAt\" from \"behaviorEvent\" where id = ?", OffsetDateTime.class,
				UUID.fromString((String) first.get("id")));
		assertThat(stored.toInstant()).isEqualTo(Instant.parse((String) first.get("occurredAt")));
	}

	private Map<String, Object> productViewEvent() {
		return eventOf(BehaviorEventType.PRODUCT_VIEW);
	}

	private Map<String, Object> eventOf(BehaviorEventType type) {
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("id", UUID.randomUUID().toString());
		event.put("eventType", type.code());
		event.put("productId", this.productId.toString());
		event.put("presentedPrice", this.presentedPrice);
		event.put("occurredAt", OCCURRED_AT);
		return event;
	}

	private void send(List<Map<String, Object>> events) throws Exception {
		this.lastEventId = UUID.fromString((String) events.get(events.size() - 1).get("id"));
		String token = this.tokens.issueAccessToken(this.consumerId, AccountRole.CONSUMER);
		this.responses.add(this.mvc
			.perform(post(EVENTS).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(Map.of("events", events))))
			.andReturn());
	}

	/** 상품 A 1개를 바로 구매한다. 가상 주문은 Idempotency-Key가 필수다(ROC-126). 브라우저처럼 주문마다 새 키를 보낸다. */
	private void orderOneOfProductA() throws Exception {
		sendOrder(new SentOrder("order-" + UUID.randomUUID(), directOrderOfProductA(1)));
	}

	private String directOrderOfProductA(int quantity) {
		return """
				{"purchasePath":"direct","items":[{"productId":"%s","quantity":%d}]}""".formatted(this.productId,
				quantity);
	}

	/** C1 토큰으로 가상 주문을 보내고, 그 응답을 "가상 구매로 보낸 가상 주문의 응답"과 응답 목록에 남긴다. */
	private void sendOrder(SentOrder order) throws Exception {
		String token = this.tokens.issueAccessToken(this.consumerId, AccountRole.CONSUMER);
		this.orderResult = this.mvc
			.perform(post(VIRTUAL_ORDERS).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
				.header(IdempotencyService.HEADER, order.idempotencyKey())
				.contentType(MediaType.APPLICATION_JSON)
				.content(order.body()))
			.andReturn();
		this.responses.add(this.orderResult);
	}

	private boolean lastSentIsOrder() {
		return lastResponse() == this.orderResult;
	}

	/** 마지막 요청이 받아들여졌는지 본다. 가상 구매는 가상 주문 API의 201, 나머지는 POST /events의 202다. */
	private void assertLastAccepted() throws Exception {
		MvcResult last = lastResponse();
		assertThat(last.getResponse().getStatus()).as(body(last)).isEqualTo(lastSentIsOrder() ? 201 : 202);
	}

	/**
	 * "저장된 이벤트"의 id. POST /events로 보냈으면 보낸 id이고, 가상 구매는 서버가 id를 만들므로 그 주문(virtualOrderId)으로
	 * 찾는다. 상품 1종 주문이라 구매 이벤트는 1건이다.
	 */
	private UUID storedEventId() throws Exception {
		if (!lastSentIsOrder()) {
			return this.lastEventId;
		}
		UUID orderId = UUID.fromString(JsonPath.read(body(this.orderResult), "$.id"));
		return this.jdbc.queryForObject("select id from \"behaviorEvent\" where \"virtualOrderId\" = ?", UUID.class,
				orderId);
	}

	/** 저장돼야 할 발생 시각. POST /events로 보냈으면 보낸 occurredAt, 가상 구매는 주문 createdAt이다(ADR-028). */
	private Instant sentOccurredAt() throws Exception {
		if (!lastSentIsOrder()) {
			return Instant.parse(OCCURRED_AT);
		}
		return Instant.parse(JsonPath.read(body(this.orderResult), "$.createdAt"));
	}

	private MvcResult lastResponse() {
		return this.responses.get(this.responses.size() - 1);
	}

	private static String body(MvcResult response) throws Exception {
		return response.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	private static List<String> idsIn(MvcResult response, String path) throws Exception {
		return JsonPath.read(response.getResponse().getContentAsString(), path);
	}

	/** 보낸 가상 주문의 Idempotency-Key와 본문. */
	private record SentOrder(String idempotencyKey, String body) {
	}

}
