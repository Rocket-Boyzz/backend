package com.naeilmarket.rocket.worldcup.service;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;

/**
 * 우승 결과 저장 요청(ROC-289)의 형식 검사. 경로의 월드컵 ID와 본문 {@code { id, winnerProductId, occurredAt }}를
 * JSON 값 그대로 받아 읽는다. 타입(UUID·시각)으로 바로 받으면 형식 오류가 Jackson에서 먼저 나 공통 {@code INVALID_INPUT}에
 * 항목 이름이 없고, 틀린 항목을 모아 알릴 수 없다.
 *
 * <ul>
 * <li>{@code worldCupId}·{@code id}·{@code winnerProductId}: uuid 8-4-4-4-12 형식 문자열(대소문자 무관).</li>
 * <li>{@code occurredAt}: 시간대(Z 또는 오프셋)가 있는 ISO 8601 시각 문자열이고 UTC 연도가 0001~9999. 행동 이벤트와 같은 규칙이다.
 * 미래 시각도 받는다(업무상 제한이 아니라 저장할 수 있는 시각인지만 본다).</li>
 * <li>본문이 없거나 JSON 객체가 아니면 세 필드가 모두 빠진 것으로 본다. 모르는 필드(서버가 채우는 consumerId·ageGroup·gender·receivedAt
 * 포함)는 읽지 않는다.</li>
 * </ul>
 * 틀린 항목은 모두 모아 400 {@code INVALID_INPUT}의 {@code details.fields}에 담는다(항목 이름 {@code worldCupId}·{@code id}·
 * {@code winnerProductId}·{@code occurredAt}).
 */
final class WorldCupResultRequest {

	/**
	 * occurredAt으로 받는 UTC 연도 범위(ISO 8601 기본 4자리 연도). 이 범위를 넘는 시각은 timestamptz에 넣지 못해 검사하지 않으면 500이
	 * 된다. 행동 이벤트의 범위와 같다.
	 */
	static final int MIN_OCCURRED_YEAR = 1;

	static final int MAX_OCCURRED_YEAR = 9999;

	private WorldCupResultRequest() {
	}

	/**
	 * @param worldCupId 경로의 월드컵 ID 문자열
	 * @param body 요청 본문(JSON 값 그대로). 없으면 {@code null}
	 * @throws BusinessException 틀린 항목이 하나라도 있으면 400 {@code INVALID_INPUT}
	 */
	static Validated validate(String worldCupId, JsonNode body) {
		List<Map<String, String>> fields = new ArrayList<>();
		UUID worldCup = uuid(worldCupId);
		if (worldCup == null) {
			fields.add(field("worldCupId", "월드컵 ID 형식이 올바르지 않습니다."));
		}
		boolean object = body != null && body.isObject();
		UUID id = object ? uuid(text(body.get("id"))) : null;
		if (id == null) {
			fields.add(field("id", "id는 uuid 형식으로 입력해 주세요."));
		}
		UUID winner = object ? uuid(text(body.get("winnerProductId"))) : null;
		if (winner == null) {
			fields.add(field("winnerProductId", "winnerProductId는 uuid 형식으로 입력해 주세요."));
		}
		Instant occurredAt = object ? instant(text(body.get("occurredAt"))) : null;
		if (occurredAt == null) {
			fields.add(field("occurredAt", "occurredAt은 시간대가 있는 ISO 8601 시각(예: 2026-11-12T05:58:10Z)으로 입력해 주세요."));
		}
		if (!fields.isEmpty()) {
			throw invalidInput(fields);
		}
		return new Validated(worldCup, id, winner, occurredAt);
	}

	/** 한 항목의 오류를 담은 400 {@code INVALID_INPUT}. */
	static BusinessException invalidField(String name, String reason) {
		return invalidInput(List.of(field(name, reason)));
	}

	private static BusinessException invalidInput(List<Map<String, String>> fields) {
		return new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
				Map.of("fields", fields));
	}

	// JSON 문자열만. 없음·null·숫자·배열·객체는 null이라 형식 오류가 된다.
	private static String text(JsonNode value) {
		return (value != null && value.isString()) ? value.stringValue() : null;
	}

	// UUID.fromString은 "1-1-1-1-1"처럼 자리수가 모자란 값도 받아 다른 id로 바꾸므로 자리를 직접 확인한다.
	private static UUID uuid(String value) {
		return (value != null && WorldCupCreateRequest.isUuid(value)) ? UUID.fromString(value) : null;
	}

	// 시간대가 없는 시각(2026-11-12T05:58:10)은 어느 시각인지 정할 수 없어 거부한다. 연도는 UTC로 바꾼 뒤 본다.
	private static Instant instant(String value) {
		if (value == null) {
			return null;
		}
		try {
			Instant instant = OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant();
			int year = instant.atOffset(ZoneOffset.UTC).getYear();
			return (year >= MIN_OCCURRED_YEAR && year <= MAX_OCCURRED_YEAR) ? instant : null;
		}
		catch (DateTimeParseException ex) {
			return null;
		}
	}

	private static Map<String, String> field(String name, String reason) {
		return Map.of("field", name, "reason", reason);
	}

	/** 형식 검사를 통과한 요청. */
	record Validated(UUID worldCupId, UUID id, UUID winnerProductId, Instant occurredAt) {
	}

}
