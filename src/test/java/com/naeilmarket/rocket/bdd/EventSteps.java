package com.naeilmarket.rocket.bdd;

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

import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 행동 이벤트 수집(features/event.feature)의 연결 코드. 준비(소비자·상품 행, 요청)와 확인(응답·저장된 행)만 한다.
 * 소비자 C1·상품 A는 시나리오마다 새로 만들어 다른 테스트 데이터와 섞이지 않게 한다.
 */
public class EventSteps {

	private static final String EVENTS = "/api/v1/events";

	private static final String OCCURRED_AT = "2026-10-20T05:58:10Z";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	private UUID consumerId;

	private UUID productId;

	private int presentedPrice;

	private UUID lastEventId;

	private MvcResult result;

	/**
	 * 예: "20대 여성 소비자 C1이 로그인해 있고". 연령대는 그대로("20대"), 성별은 저장 값("여"·"남")으로 받는다.
	 */
	@Given("^(\\d+대|60세 이상) (여|남)성 소비자 C1이 로그인해 있고$")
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
		int categoryId = this.jdbc.queryForObject("insert into category (depth, name) values (1, ?) returning id",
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

	@When("C1이 연령대를 {word}, 성별을 {word}으로 적어 상품 A 상세 조회 이벤트를 보내면")
	public void sendViewWithClientProfile(String ageGroup, String gender) throws Exception {
		Map<String, Object> event = productViewEvent();
		event.put("ageGroup", ageGroup);
		event.put("gender", gender);
		send(event);
	}

	@Then("저장된 이벤트의 연령대는 {word}이고 성별은 {word}다")
	public void savedProfile(String ageGroup, String gender) {
		assertThat(this.result.getResponse().getStatus()).isEqualTo(202);
		Map<String, Object> row = this.jdbc.queryForMap(
				"select \"consumerId\", \"ageGroup\", gender from \"behaviorEvent\" where id = ?", this.lastEventId);
		assertThat(row).containsEntry("consumerId", this.consumerId)
			.containsEntry("ageGroup", ageGroup)
			.containsEntry("gender", gender);
	}

	private Map<String, Object> productViewEvent() {
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("id", UUID.randomUUID().toString());
		event.put("eventType", "product_view");
		event.put("productId", this.productId.toString());
		event.put("presentedPrice", this.presentedPrice);
		event.put("occurredAt", OCCURRED_AT);
		return event;
	}

	private void send(Map<String, Object> event) throws Exception {
		this.lastEventId = UUID.fromString((String) event.get("id"));
		String token = this.tokens.issueAccessToken(this.consumerId, AccountRole.CONSUMER);
		this.result = this.mvc
			.perform(post(EVENTS).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(Map.of("events", List.of(event)))))
			.andReturn();
	}

}
