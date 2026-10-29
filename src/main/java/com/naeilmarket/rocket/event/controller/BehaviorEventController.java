package com.naeilmarket.rocket.event.controller;

import java.util.List;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.event.dto.BehaviorEventRecordResult;
import com.naeilmarket.rocket.event.persistence.BehaviorEventRecorder;
import com.naeilmarket.rocket.event.service.BehaviorEventService;

/**
 * 행동 이벤트 수집 API(API 명세서 §9, ADR-015). 소비자만 부른다(경로 규칙 {@code /events/**}, 기업·운영자는 403
 * {@code CONSUMER_ONLY}). 필수값 검사는 이벤트 단위 오류({@code INVALID_EVENT})로 응답해야 해서 Bean Validation이 아니라
 * 서비스에서 한다.
 */
@RestController
@RequestMapping("/api/v1/events")
public class BehaviorEventController {

	private final BehaviorEventService service;

	public BehaviorEventController(BehaviorEventService service) {
		this.service = service;
	}

	// 본문이 없으면 events가 없는 것으로 보고 INVALID_EVENT로 응답한다. 본문이 JSON이 아니면 공통 INVALID_INPUT이다.
	@PostMapping
	public ResponseEntity<EventBatchResponse> collect(@RequestBody(required = false) EventBatchRequest request,
			@AuthenticationPrincipal AuthenticatedAccount account) {
		BehaviorEventRecordResult result = this.service.collect(account, (request != null) ? request.events() : null);
		return ResponseEntity.status(HttpStatus.ACCEPTED).body(EventBatchResponse.from(result));
	}

	/**
	 * 이벤트 묶음 요청. 이벤트는 JSON 값 그대로({@link JsonNode}) 받는다. 필드를 UUID·숫자·시각 타입으로 받으면 형식 오류가
	 * Jackson에서 먼저 나 공통 {@code INVALID_INPUT}이 되고, 어느 이벤트가 틀렸는지 알려 줄 수 없으며, 소수 가격(4500.5)이
	 * 정수로 잘려 들어온다.
	 */
	public record EventBatchRequest(JsonNode events) {
	}

	/**
	 * 202 응답. 저장 결과({@link BehaviorEventRecorder})를 그대로 싣는다.
	 */
	public record EventBatchResponse(List<UUID> saved, List<UUID> duplicates) {

		static EventBatchResponse from(BehaviorEventRecordResult result) {
			return new EventBatchResponse(result.saved(), result.duplicates());
		}

	}

}
