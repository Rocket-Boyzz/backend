package com.naeilmarket.rocket.event;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;

/**
 * 요청 본문의 {@code events}(JSON 값 그대로)를 검사해 {@link ReceivedEvent}로 바꾼다(API 명세서 §9, ADR-015).
 * 하나라도 틀리면 400 {@code INVALID_EVENT}로 묶음 전체를 거부한다.
 */
final class ReceivedEventParser {

	private ReceivedEventParser() {
	}

	/**
	 * @param events 요청 본문의 {@code events} 값. 없으면 {@code null}
	 * @throws BusinessException {@code INVALID_EVENT}(400): events가 없거나 null·빈 배열·배열이 아닐 때
	 */
	static List<ReceivedEvent> parseAll(JsonNode events) {
		if (events == null || !events.isArray() || events.isEmpty()) {
			throw invalidEvent(List.of());
		}
		List<ReceivedEvent> received = new ArrayList<>();
		for (JsonNode event : events) {
			BehaviorEventType type = BehaviorEventType.fromCode(event.get("eventType").asString()).orElseThrow();
			boolean purchase = type == BehaviorEventType.VIRTUAL_PURCHASE;
			received.add(new ReceivedEvent(UUID.fromString(event.get("id").asString()), type,
					UUID.fromString(event.get("productId").asString()), event.get("presentedPrice").intValue(),
					purchase ? event.get("quantity").intValue() : null,
					purchase ? UUID.fromString(event.get("virtualOrderId").asString()) : null,
					Instant.parse(event.get("occurredAt").asString())));
		}
		return received;
	}

	/**
	 * 문제가 된 이벤트 id를 {@link BehaviorEventRecorder#EVENT_IDS_DETAIL}에 담은 {@code INVALID_EVENT}.
	 * @param eventIds 문제가 된 이벤트 id(요청 순서)
	 */
	static BusinessException invalidEvent(List<String> eventIds) {
		Map<String, Object> details = new LinkedHashMap<>();
		details.put(BehaviorEventRecorder.EVENT_IDS_DETAIL, List.copyOf(eventIds));
		return new BusinessException(ErrorCode.INVALID_EVENT, ErrorCode.INVALID_EVENT.message(), details);
	}

}
