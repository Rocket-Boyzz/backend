package com.naeilmarket.rocket.pricerating.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;

/**
 * 가격 평가 저장 요청(ROC-314)의 형식 검사. 경로의 주문 ID와 본문 {@code { productId, rating }}을 JSON 값 그대로 받아 읽는다.
 * 타입(UUID·열거형)으로 바로 받으면 형식 오류가 Jackson에서 먼저 나 공통 {@code INVALID_INPUT}에 항목 이름이 없고, 틀린 항목을 모아
 * 알릴 수 없다(월드컵 우승 결과 저장 {@code WorldCupResultRequest}와 같은 방식).
 *
 * <ul>
 * <li>{@code virtualOrderId}·{@code productId}: uuid 8-4-4-4-12 형식 문자열(대소문자 무관). {@link UUID#fromString}은
 * "1-1-1-1-1" 같은 줄인 형식도 받으므로 자리를 직접 확인한다.</li>
 * <li>{@code rating}: {@code expensive}·{@code fair}·{@code cheap} 중 하나인 JSON 문자열. 대소문자·앞뒤 공백을 바꿔 받지 않는다
 * ({@code "priceRating".rating} CHECK와 같은 값).</li>
 * <li>본문이 없거나 JSON 객체가 아니면 두 필드가 모두 빠진 것으로 본다. 모르는 필드는 읽지 않는다.</li>
 * </ul>
 * 틀린 항목은 모두 모아 400 {@code INVALID_INPUT}의 {@code details.fields}에 담는다(항목 이름 {@code virtualOrderId}·
 * {@code productId}·{@code rating}).
 */
final class PriceRatingRequest {

	static final Set<String> RATINGS = Set.of("expensive", "fair", "cheap");

	private static final Pattern UUID_FORMAT = Pattern
		.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

	private PriceRatingRequest() {
	}

	/**
	 * @param virtualOrderId 경로의 주문 ID 문자열
	 * @param body 요청 본문(JSON 값 그대로). 없으면 {@code null}
	 * @throws BusinessException 틀린 항목이 하나라도 있으면 400 {@code INVALID_INPUT}
	 */
	static Validated validate(String virtualOrderId, JsonNode body) {
		List<Map<String, String>> fields = new ArrayList<>();
		UUID orderId = uuid(virtualOrderId);
		if (orderId == null) {
			fields.add(field("virtualOrderId", "주문 ID 형식이 올바르지 않습니다."));
		}
		boolean object = body != null && body.isObject();
		UUID productId = object ? uuid(text(body.get("productId"))) : null;
		if (productId == null) {
			fields.add(field("productId", "productId는 uuid 형식으로 입력해 주세요."));
		}
		String rating = object ? text(body.get("rating")) : null;
		if (rating == null || !RATINGS.contains(rating)) {
			fields.add(field("rating", "rating은 expensive, fair, cheap 중 하나로 입력해 주세요."));
		}
		if (!fields.isEmpty()) {
			throw new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
					Map.of("fields", fields));
		}
		return new Validated(orderId, productId, rating);
	}

	// JSON 문자열만. 없음·null·숫자·배열·객체는 null이라 형식 오류가 된다.
	private static String text(JsonNode value) {
		return (value != null && value.isString()) ? value.stringValue() : null;
	}

	private static UUID uuid(String value) {
		return (value != null && UUID_FORMAT.matcher(value).matches()) ? UUID.fromString(value) : null;
	}

	private static Map<String, String> field(String name, String reason) {
		return Map.of("field", name, "reason", reason);
	}

	/** 형식 검사를 통과한 요청. */
	record Validated(UUID virtualOrderId, UUID productId, String rating) {
	}

}
