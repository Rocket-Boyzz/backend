package com.naeilmarket.rocket.event.service;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.event.dto.ReceivedEvent;
import com.naeilmarket.rocket.event.entity.BehaviorEventType;
import com.naeilmarket.rocket.event.persistence.BehaviorEventRecorder;

/**
 * 요청 본문의 {@code events}(JSON 값 그대로)를 검사해 {@link ReceivedEvent}로 바꾼다(API 명세서 §9, ADR-015).
 * 하나라도 틀리면 400 {@code INVALID_EVENT}로 묶음 전체를 거부한다.
 *
 * <ul>
 * <li>모든 이벤트: {@code id}·{@code productId}는 UUID 문자열, {@code eventType}은 impression·product_view·cart_add 중
 * 하나, {@code presentedPrice}는 1 이상의 JSON 정수, {@code occurredAt}은 시간대(Z 또는 오프셋)가 있는 ISO 8601 시각
 * 문자열이고 UTC 연도가 0001~9999.</li>
 * <li>virtual_purchase는 다른 값이 모두 맞아도 거부한다. 가상 구매 이벤트는 가상 주문 API가 주문 저장과 같은 트랜잭션에서
 * 기록한다(ADR-028). 그래서 {@code quantity}·{@code virtualOrderId}도 어떤 이벤트에든 있으면 거부한다. JSON null은 없는 것으로
 * 본다.</li>
 * <li>숫자를 문자열로 보내거나("4500") 소수(4500.0)로 보내면 바꾸지 않고 거부한다. 잘라 저장하면 화면에 제시한 가격과
 * 달라진다.</li>
 * <li>서버가 채우는 값(consumerId·ageGroup·gender·categoryId·receivedAt)은 보내도 읽지 않는다.</li>
 * </ul>
 * 오류 {@code details}에는 문제가 된 이벤트를 요청 순서대로 모두 담는다. id를 읽을 수 있으면
 * {@link BehaviorEventRecorder#EVENT_IDS_DETAIL}에, id가 없거나 UUID가 아니거나 이벤트가 객체가 아니면 묶음 안
 * 위치(0부터)를 {@value #EVENT_INDEXES_DETAIL}에 담는다. 위치로 담을 이벤트가 없으면 {@value #EVENT_INDEXES_DETAIL}
 * 키를 넣지 않는다.
 */
public final class ReceivedEventParser {

	/**
	 * 오류 {@code details}에서 id를 읽을 수 없는 이벤트의 묶음 안 위치(0부터, 정수 배열)의 키.
	 */
	static final String EVENT_INDEXES_DETAIL = "eventIndexes";

	static final int MIN_PRESENTED_PRICE = 1;

	/**
	 * occurredAt으로 받는 UTC 연도 범위(ISO 8601 기본 4자리 연도). 업무상 미래·과거 제한이 아니라 저장할 수 있는 시각인지만
	 * 본다. 이 범위를 넘는 시각(예: +300000년)은 timestamptz에 넣지 못해 검사하지 않으면 500이 된다.
	 */
	static final int MIN_OCCURRED_YEAR = 1;

	static final int MAX_OCCURRED_YEAR = 9999;

	// 8-4-4-4-12 16진수만 받는다. UUID.fromString은 "1-1-1-1-1"처럼 자리수가 모자란 값도 받아 다른 id로 바꾼다.
	private static final Pattern UUID_FORMAT = Pattern
		.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

	private ReceivedEventParser() {
	}

	/**
	 * @param events 요청 본문의 {@code events} 값. 없으면 {@code null}
	 * @return 요청 순서대로 읽은 이벤트
	 * @throws BusinessException {@code INVALID_EVENT}(400): events가 없거나 null·빈 배열·배열이 아닐 때(details의
	 * eventIds는 빈 배열), 틀린 이벤트가 하나라도 있을 때
	 */
	static List<ReceivedEvent> parseAll(JsonNode events) {
		if (events == null || !events.isArray() || events.isEmpty()) {
			throw invalidEvent(List.of());
		}
		List<ReceivedEvent> received = new ArrayList<>();
		List<String> invalidIds = new ArrayList<>();
		List<Integer> invalidIndexes = new ArrayList<>();
		for (int index = 0; index < events.size(); index++) {
			JsonNode event = events.get(index);
			Optional<UUID> id = event.isObject() ? uuid(event.get("id")) : Optional.empty();
			if (id.isEmpty()) {
				invalidIndexes.add(index);
				continue;
			}
			parse(id.get(), event).ifPresentOrElse(received::add, () -> invalidIds.add(id.get().toString()));
		}
		if (!invalidIds.isEmpty() || !invalidIndexes.isEmpty()) {
			throw invalidEvent(invalidIds, invalidIndexes);
		}
		return received;
	}

	/**
	 * 문제가 된 이벤트 id를 {@link BehaviorEventRecorder#EVENT_IDS_DETAIL}에 담은 {@code INVALID_EVENT}.
	 * @param eventIds 문제가 된 이벤트 id(요청 순서)
	 */
	static BusinessException invalidEvent(List<String> eventIds) {
		return invalidEvent(eventIds, List.of());
	}

	private static BusinessException invalidEvent(List<String> eventIds, List<Integer> eventIndexes) {
		Map<String, Object> details = new LinkedHashMap<>();
		details.put(BehaviorEventRecorder.EVENT_IDS_DETAIL, List.copyOf(eventIds));
		if (!eventIndexes.isEmpty()) {
			details.put(EVENT_INDEXES_DETAIL, List.copyOf(eventIndexes));
		}
		return new BusinessException(ErrorCode.INVALID_EVENT, ErrorCode.INVALID_EVENT.message(), details);
	}

	/**
	 * id를 뺀 나머지 값을 읽는다. 하나라도 틀리면 비어 있다.
	 */
	private static Optional<ReceivedEvent> parse(UUID id, JsonNode event) {
		Optional<BehaviorEventType> type = string(event.get("eventType")).flatMap(BehaviorEventType::fromCode)
			.filter((eventType) -> eventType != BehaviorEventType.VIRTUAL_PURCHASE);
		Optional<UUID> productId = uuid(event.get("productId"));
		Optional<Integer> presentedPrice = integer(event.get("presentedPrice"), MIN_PRESENTED_PRICE,
				Integer.MAX_VALUE);
		Optional<Instant> occurredAt = instant(event.get("occurredAt"));
		boolean hasPurchaseFields = !isAbsent(event.get("quantity")) || !isAbsent(event.get("virtualOrderId"));
		if (type.isEmpty() || productId.isEmpty() || presentedPrice.isEmpty() || occurredAt.isEmpty()
				|| hasPurchaseFields) {
			return Optional.empty();
		}
		return Optional.of(new ReceivedEvent(id, type.get(), productId.get(), presentedPrice.get(), occurredAt.get()));
	}

	// 키가 없거나 JSON null.
	private static boolean isAbsent(JsonNode value) {
		return value == null || value.isNull() || value.isMissingNode();
	}

	private static Optional<String> string(JsonNode value) {
		return (value != null && value.isString()) ? Optional.of(value.stringValue()) : Optional.empty();
	}

	private static Optional<UUID> uuid(JsonNode value) {
		return string(value).filter((text) -> UUID_FORMAT.matcher(text).matches()).map(UUID::fromString);
	}

	// int 범위의 JSON 정수만. 소수(4500.0)·문자열("4500")·int를 넘는 정수는 거부한다.
	private static Optional<Integer> integer(JsonNode value, int min, int max) {
		if (value == null || !value.isInt()) {
			return Optional.empty();
		}
		int number = value.intValue();
		return (number >= min && number <= max) ? Optional.of(number) : Optional.empty();
	}

	// 시간대가 없는 시각(2026-10-20T05:58:10)은 어느 시각인지 정할 수 없어 거부한다. 연도는 UTC로 바꾼 뒤 본다.
	private static Optional<Instant> instant(JsonNode value) {
		return string(value).flatMap((text) -> {
			try {
				return Optional.of(OffsetDateTime.parse(text, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant());
			}
			catch (DateTimeParseException ex) {
				return Optional.empty();
			}
		}).filter((instant) -> {
			int year = instant.atOffset(ZoneOffset.UTC).getYear();
			return year >= MIN_OCCURRED_YEAR && year <= MAX_OCCURRED_YEAR;
		});
	}

}
