package com.naeilmarket.rocket.virtualorder.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.virtualorder.dto.VirtualOrderRequest;

/**
 * 가상 주문 요청 본문을 검증하고 주문할 상품·수량 목록으로 바꾼다. DB를 보지 않는다.
 *
 * <p>
 * 형식 오류는 모두 모아 {@code INVALID_INPUT}의 {@code details.fields}({@code [{ field, reason }]},
 * GlobalExceptionHandler와 같은 형식)로 한 번에 알려 준다.
 */
final class VirtualOrderRequestValidator {

	static final Set<String> PURCHASE_PATHS = Set.of("cart", "direct");

	static final int MAX_PAY_LABEL_LENGTH = 50;

	// virtualOrderItem.quantity CHECK (quantity between 1 and 99)와 같은 범위
	static final int MIN_QUANTITY = 1;

	static final int MAX_QUANTITY = 99;

	// 한 주문의 상품 수 상한(docs/adr/2026-10-30-virtual-order-limits.md). 합계(long) 계산 범위의 근거이기도 하다.
	static final int MAX_ITEMS = 50;

	// UUID.fromString은 "1-1-1-1-1" 같은 줄인 형식도 받아 주므로 8-4-4-4-12 자리를 직접 확인한다.
	private static final Pattern UUID_FORMAT = Pattern
		.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

	private VirtualOrderRequestValidator() {
	}

	/**
	 * @return 요청 순서대로의 상품·수량
	 * @throws BusinessException 형식 오류가 하나라도 있으면 {@code INVALID_INPUT}, 형식은 맞지만 수량이 1~99 밖이면
	 * {@code INVALID_QUANTITY}
	 */
	static List<OrderLine> validate(VirtualOrderRequest request) {
		List<Map<String, String>> fields = new ArrayList<>();
		String purchasePath = request.purchasePath();
		if (purchasePath == null || purchasePath.isEmpty()) {
			fields.add(field("purchasePath", "구매 경로를 입력해 주세요."));
		}
		else if (!PURCHASE_PATHS.contains(purchasePath)) {
			fields.add(field("purchasePath", "구매 경로는 cart 또는 direct여야 합니다."));
		}
		List<OrderLine> lines = validateItems(request.items(), fields);
		String payLabel = request.payLabel();
		// 글자 수는 화면에 보이는 문자(코드 포인트) 기준으로 센다.
		if (payLabel != null && payLabel.codePointCount(0, payLabel.length()) > MAX_PAY_LABEL_LENGTH) {
			fields.add(field("payLabel", "결제 수단 이름은 " + MAX_PAY_LABEL_LENGTH + "자 이하로 입력해 주세요."));
		}
		if (!fields.isEmpty()) {
			throw new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
					Map.of("fields", fields));
		}
		// 수량 범위는 형식 오류가 없을 때만 따로 알려 준다.
		if (lines.stream().anyMatch((line) -> line.quantity() < MIN_QUANTITY || line.quantity() > MAX_QUANTITY)) {
			throw new BusinessException(ErrorCode.INVALID_QUANTITY);
		}
		return lines;
	}

	private static List<OrderLine> validateItems(List<VirtualOrderRequest.Item> items,
			List<Map<String, String>> fields) {
		if (items == null || items.isEmpty()) {
			fields.add(field("items", "주문할 상품을 하나 이상 넣어 주세요."));
			return List.of();
		}
		// 상한을 넘으면 항목을 하나씩 보지 않고 바로 알려 준다. 항목마다 오류를 늘어놓지 않기 위해서다.
		if (items.size() > MAX_ITEMS) {
			fields.add(field("items", "한 번에 " + MAX_ITEMS + "개 상품까지 주문할 수 있습니다."));
			return List.of();
		}
		List<OrderLine> lines = new ArrayList<>(items.size());
		Set<UUID> seen = new HashSet<>();
		for (int i = 0; i < items.size(); i++) {
			String prefix = "items[" + i + "]";
			VirtualOrderRequest.Item item = items.get(i);
			if (item == null) {
				fields.add(field(prefix, "주문할 상품 정보를 입력해 주세요."));
				continue;
			}
			UUID productId = productId(item.productId(), prefix + ".productId", fields);
			// 같은 상품은 수량을 합치지 않고 거부한다. 대소문자만 다른 ID도 같은 상품이다.
			if (productId != null && !seen.add(productId)) {
				fields.add(field(prefix + ".productId", "같은 상품을 두 번 넣을 수 없습니다. 수량으로 입력해 주세요."));
				productId = null;
			}
			Integer quantity = quantity(item.quantity(), prefix + ".quantity", fields);
			if (productId != null && quantity != null) {
				lines.add(new OrderLine(productId, quantity));
			}
		}
		return lines;
	}

	private static UUID productId(String value, String name, List<Map<String, String>> fields) {
		if (value == null || value.isEmpty()) {
			fields.add(field(name, "상품 ID를 입력해 주세요."));
			return null;
		}
		if (!UUID_FORMAT.matcher(value).matches()) {
			fields.add(field(name, "상품 ID 형식이 올바르지 않습니다."));
			return null;
		}
		return UUID.fromString(value);
	}

	/**
	 * JSON 정수만 받는다. 1.5·"2"처럼 정수가 아닌 값은 형식 오류다. int 범위를 넘는 정수는 범위 밖(INVALID_QUANTITY)으로
	 * 보이도록 {@link Integer#MAX_VALUE}로 바꾼다.
	 */
	private static Integer quantity(JsonNode value, String name, List<Map<String, String>> fields) {
		if (value == null || value.isNull() || value.isMissingNode()) {
			fields.add(field(name, "수량을 입력해 주세요."));
			return null;
		}
		if (!value.isIntegralNumber()) {
			fields.add(field(name, "수량은 정수로 입력해 주세요."));
			return null;
		}
		return value.canConvertToInt() ? value.intValue() : Integer.MAX_VALUE;
	}

	private static Map<String, String> field(String name, String reason) {
		return Map.of("field", name, "reason", reason);
	}

	/**
	 * 검증을 마친 주문 상품 한 줄.
	 */
	record OrderLine(UUID productId, int quantity) {
	}

}
