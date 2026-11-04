package com.naeilmarket.rocket.ai.client;

import java.util.LinkedHashMap;
import java.util.Map;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

/**
 * AI 서버가 돌려준 오류의 {@code message}·{@code details}를 브라우저로 내보내기 전에 거르는 제한. 상대 서버가 쓴 값이 그대로
 * 공통 오류 응답과 로그로 나가므로, 크기와 모양을 제한해 응답이 커지거나 내부 구조가 통째로 노출되지 않게 한다.
 * 접수·작업 조회의 오류 응답({@link com.naeilmarket.rocket.common.error.ForwardedErrorException})과 FAILED 작업의
 * {@link AiJobError}에 같은 제한을 쓴다.
 *
 * <ul>
 * <li>{@code message}: 코드 포인트 기준 {@value #MAX_MESSAGE_CODE_POINTS}자까지(서로게이트 쌍을 자르지 않는다).</li>
 * <li>{@code details}: 직렬화 크기가 {@value #MAX_DETAILS_BYTES}바이트를 넘거나 중첩 깊이가 {@value #MAX_DETAILS_DEPTH}를
 * 넘으면 {@code traceId}·{@code attempts}만 남긴 객체로 줄인다(둘 다 없으면 빈 객체). 객체가 아니면 빈 객체다.</li>
 * </ul>
 */
final class AiErrorLimits {

	static final int MAX_MESSAGE_CODE_POINTS = 500;

	static final int MAX_DETAILS_BYTES = 8192;

	/** 객체·배열을 한 단계로 센다. {@code details} 자신이 1단계다. */
	static final int MAX_DETAILS_DEPTH = 5;

	/** 줄인 뒤에도 남기는 값(실행 ID·시도 횟수)의 문자열 최대 길이. */
	private static final int MAX_TRACE_ID_LENGTH = 128;

	private static final TypeReference<Map<String, Object>> JSON_OBJECT = new TypeReference<>() {
	};

	private AiErrorLimits() {
	}

	/**
	 * @return 코드 포인트 500자로 자른 메시지. 입력이 {@code null}이면 {@code null}
	 */
	static String limitMessage(String message) {
		if (message == null || message.codePointCount(0, message.length()) <= MAX_MESSAGE_CODE_POINTS) {
			return message;
		}
		return message.substring(0, message.offsetByCodePoints(0, MAX_MESSAGE_CODE_POINTS));
	}

	/**
	 * @param details AI 오류의 {@code details} 노드. 없거나 객체가 아니면 빈 맵
	 */
	static Map<String, Object> limitDetails(JsonNode details) {
		if (details == null || !details.isObject()) {
			return Map.of();
		}
		if (depth(details) > MAX_DETAILS_DEPTH || serializedSize(details) > MAX_DETAILS_BYTES) {
			return keepOnlyTraceIdAndAttempts(details);
		}
		return AiServerClient.JSON.convertValue(details, JSON_OBJECT);
	}

	private static Map<String, Object> keepOnlyTraceIdAndAttempts(JsonNode details) {
		Map<String, Object> kept = new LinkedHashMap<>();
		JsonNode traceId = details.get("traceId");
		if (traceId != null && traceId.isString() && traceId.stringValue().length() <= MAX_TRACE_ID_LENGTH) {
			kept.put("traceId", traceId.stringValue());
		}
		JsonNode attempts = details.get("attempts");
		if (attempts != null && attempts.isIntegralNumber() && attempts.canConvertToInt()) {
			kept.put("attempts", attempts.intValue());
		}
		return kept;
	}

	private static int depth(JsonNode node) {
		if (!node.isObject() && !node.isArray()) {
			return 0;
		}
		int deepest = 0;
		for (JsonNode child : node) {
			deepest = Math.max(deepest, depth(child));
		}
		return 1 + deepest;
	}

	private static int serializedSize(JsonNode node) {
		try {
			return AiServerClient.JSON.writeValueAsBytes(node).length;
		}
		catch (JacksonException ex) {
			// 직렬화할 수 없는 값은 크기를 알 수 없으므로 너무 큰 것으로 본다.
			return Integer.MAX_VALUE;
		}
	}

}
