package com.naeilmarket.rocket.event.dto;

import java.util.UUID;

import tools.jackson.databind.JsonNode;

/**
 * 이벤트 묶음 요청. 이벤트는 JSON 값 그대로({@link JsonNode}) 받는다. 필드를 UUID·숫자·시각 타입으로 받으면 형식 오류가
 * Jackson에서 먼저 나 공통 {@code INVALID_INPUT}이 되고, 어느 이벤트가 틀렸는지 알려 줄 수 없으며, 소수 가격(4500.5)이
 * 정수로 잘려 들어온다.
 */
public record EventBatchRequest(JsonNode events) {
}
