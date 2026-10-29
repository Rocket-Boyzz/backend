package com.naeilmarket.rocket.bdd;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * 장보기 상품 목록·상세(소비자) 문장의 연결 코드. D1은 {@link ProductRegisterSteps}가 준비한 등록 건이다.
 */
public class ShoppingSteps {

	private static final String PRODUCTS = "/api/v1/products";

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private ProductRegisterSteps productRegister;

	private List<Map<String, Object>> listedItems;

	private MvcResult result;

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
		this.result = this.mvc.perform(asConsumer(get(PRODUCTS + "/" + id))).andReturn();
	}

	@Then("응답 상태 코드는 {int}다")
	public void statusCodeIs(int expected) {
		assertThat(this.result.getResponse().getStatus()).isEqualTo(expected);
	}

	private MockHttpServletRequestBuilder asConsumer(MockHttpServletRequestBuilder request) {
		return request.header(HttpHeaders.AUTHORIZATION,
				"Bearer " + this.tokens.issueAccessToken(UUID.randomUUID(), AccountRole.CONSUMER));
	}

}
