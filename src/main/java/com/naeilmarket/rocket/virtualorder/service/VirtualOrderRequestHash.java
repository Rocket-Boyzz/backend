package com.naeilmarket.rocket.virtualorder.service;

import java.util.List;
import java.util.Locale;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.virtualorder.dto.VirtualOrderRequest;

/**
 * 가상 주문의 요청 해시(Idempotency-Key로 "같은 요청"인지 가르는 값, ADR 2026-11-02-virtual-order-idempotency).
 *
 * <p>
 * 서버가 읽는 값만, 서버가 같게 보는 값은 같게 정규화해 JSON 한 줄로 만든 뒤 {@link IdempotencyService#hash}에 넘긴다.
 * <ul>
 * <li>필드는 {@code purchasePath}, {@code items[{productId, quantity}]}, {@code payLabel}만 이 순서로 쓴다. 본문의 필드 순서와
 * 서버가 무시하는 필드(가격·합계·consumerId 등)는 해시에 들어가지 않는다.</li>
 * <li>{@code productId}가 uuid 형식이면 소문자로 바꾼다(검증기도 대소문자를 무시하고 같은 상품으로 본다). 형식이 아니면 그대로
 * 쓴다.</li>
 * <li>{@code quantity}는 받은 JSON 값 그대로({@code 2}와 {@code "2"}는 다르다). 빠진 값과 {@code null}은 같다.</li>
 * <li>{@code items}의 순서는 그대로 둔다. 응답 항목 순서가 요청 순서라 순서가 다르면 다른 요청이다.</li>
 * <li>{@code payLabel}은 바꾸지 않는다. 빠진 값과 {@code null}은 같고(둘 다 NULL로 저장), 빈 문자열은 다르다.</li>
 * </ul>
 * 형식 오류가 있는 본문도 해시를 만든다. 검사는 그 뒤 {@link IdempotencyService#execute} 안에서 한다.
 */
final class VirtualOrderRequestHash {

	static final String METHOD = "POST";

	static final String PATH = "/api/v1/virtual-orders";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private VirtualOrderRequestHash() {
	}

	static String of(VirtualOrderRequest request) {
		return IdempotencyService.hash(METHOD, PATH, canonicalBody(request));
	}

	/**
	 * 정규화한 본문 JSON. JSON으로 쓰므로 값 안의 줄바꿈·따옴표가 다른 필드와 섞이지 않는다.
	 */
	static String canonicalBody(VirtualOrderRequest request) {
		ObjectNode body = JSON.createObjectNode();
		body.put("purchasePath", request.purchasePath());
		List<VirtualOrderRequest.Item> items = request.items();
		if (items == null) {
			body.putNull("items");
		}
		else {
			ArrayNode array = body.putArray("items");
			for (VirtualOrderRequest.Item item : items) {
				if (item == null) {
					array.addNull();
					continue;
				}
				ObjectNode line = array.addObject();
				line.put("productId", normalizeProductId(item.productId()));
				JsonNode quantity = item.quantity();
				if (quantity == null || quantity.isMissingNode()) {
					line.putNull("quantity");
				}
				else {
					line.set("quantity", quantity);
				}
			}
		}
		body.put("payLabel", request.payLabel());
		return JSON.writeValueAsString(body);
	}

	private static String normalizeProductId(String productId) {
		if (productId != null && VirtualOrderRequestValidator.UUID_FORMAT.matcher(productId).matches()) {
			return productId.toLowerCase(Locale.ROOT);
		}
		return productId;
	}

}
