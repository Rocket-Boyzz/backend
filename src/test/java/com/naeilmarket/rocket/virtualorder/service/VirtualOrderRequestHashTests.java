package com.naeilmarket.rocket.virtualorder.service;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.DoubleNode;
import tools.jackson.databind.node.IntNode;
import tools.jackson.databind.node.StringNode;

import com.naeilmarket.rocket.virtualorder.dto.VirtualOrderRequest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-126: 가상 주문 요청 해시의 정규화 규칙(ADR 2026-11-02-virtual-order-idempotency). DB 없이 확인한다.
 */
class VirtualOrderRequestHashTests {

	private static final String P1 = "0f8fad5b-d9cb-469f-a165-70867728950e";

	private static final String P2 = "7c9e6679-7425-40de-944b-e07fc1f90ae7";

	@Test
	@DisplayName("정규화한 본문은 purchasePath·items·payLabel만 이 순서로 담은 JSON 한 줄이다")
	void canonicalBodyShape() {
		VirtualOrderRequest request = new VirtualOrderRequest("cart",
				List.of(item(P1.toUpperCase(), IntNode.valueOf(2)), item(P2, null)), "내일페이");

		assertThat(VirtualOrderRequestHash.canonicalBody(request)).isEqualTo("""
				{"purchasePath":"cart","items":[{"productId":"%s","quantity":2},{"productId":"%s","quantity":null}],\
				"payLabel":"내일페이"}""".formatted(P1, P2));
	}

	@Test
	@DisplayName("uuid 형식 productId의 대소문자와 payLabel 생략(null)은 같은 요청이다")
	void sameRequests() {
		assertThat(hash("direct", List.of(item(P1, IntNode.valueOf(1))), null))
			.isEqualTo(hash("direct", List.of(item(P1.toUpperCase(), IntNode.valueOf(1))), null));
	}

	@Test
	@DisplayName("항목 순서·수량·수량 타입·payLabel 빈 문자열·uuid 형식이 아닌 ID의 대소문자는 다른 요청이다")
	void differentRequests() {
		String base = hash("cart", List.of(item(P1, IntNode.valueOf(1)), item(P2, IntNode.valueOf(1))), null);

		assertThat(hash("cart", List.of(item(P2, IntNode.valueOf(1)), item(P1, IntNode.valueOf(1))), null))
			.isNotEqualTo(base);
		assertThat(hash("cart", List.of(item(P1, IntNode.valueOf(2)), item(P2, IntNode.valueOf(1))), null))
			.isNotEqualTo(base);
		assertThat(hash("cart", List.of(item(P1, StringNode.valueOf("1")), item(P2, IntNode.valueOf(1))), null))
			.isNotEqualTo(base);
		assertThat(hash("cart", List.of(item(P1, DoubleNode.valueOf(1.0)), item(P2, IntNode.valueOf(1))), null))
			.isNotEqualTo(base);
		assertThat(hash("cart", List.of(item(P1, IntNode.valueOf(1)), item(P2, IntNode.valueOf(1))), ""))
			.isNotEqualTo(base);
		assertThat(hash("direct", List.of(item("abc", IntNode.valueOf(1))), null))
			.isNotEqualTo(hash("direct", List.of(item("ABC", IntNode.valueOf(1))), null));
	}

	@Test
	@DisplayName("값 안의 줄바꿈·따옴표가 다른 필드 경계와 섞이지 않는다")
	void valuesDoNotLeakAcrossFields() {
		assertThat(hash("cart\",\"x", List.of(item(P1, IntNode.valueOf(1))), null))
			.isNotEqualTo(hash("cart", List.of(item(P1, IntNode.valueOf(1))), "\",\"x"));
		assertThat(hash("cart\n", List.of(item(P1, IntNode.valueOf(1))), null))
			.isNotEqualTo(hash("cart", List.of(item(P1, IntNode.valueOf(1))), "\n"));
	}

	@Test
	@DisplayName("items가 null이거나 null 원소가 있는 본문도 해시를 만든다(검사는 그 뒤에 한다)")
	void hashesMalformedBodies() {
		assertThat(VirtualOrderRequestHash.of(new VirtualOrderRequest(null, null, null))).hasSize(64);
		assertThat(VirtualOrderRequestHash.canonicalBody(new VirtualOrderRequest("cart", Arrays.asList(null, null),
				null)))
			.isEqualTo("{\"purchasePath\":\"cart\",\"items\":[null,null],\"payLabel\":null}");
	}

	private static String hash(String purchasePath, List<VirtualOrderRequest.Item> items, String payLabel) {
		return VirtualOrderRequestHash.of(new VirtualOrderRequest(purchasePath, items, payLabel));
	}

	private static VirtualOrderRequest.Item item(String productId, JsonNode quantity) {
		return new VirtualOrderRequest.Item(productId, quantity);
	}

}
