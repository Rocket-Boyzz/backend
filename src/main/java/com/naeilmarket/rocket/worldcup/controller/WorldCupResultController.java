package com.naeilmarket.rocket.worldcup.controller;

import tools.jackson.databind.JsonNode;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.worldcup.dto.WorldCupResultResponse;
import com.naeilmarket.rocket.worldcup.service.WorldCupResultService;

/**
 * 소비자 월드컵 우승 결과 저장 API(ROC-289, 공통 ADR-070 제안·공통 ADR-026, ADR 2026-11-12-consumer-world-cup-api).
 * 소비자만 부른다(경로 규칙 {@code /world-cups/**}, 기업·운영자는 403 {@code CONSUMER_ONLY}).
 *
 * <p>
 * 본문은 JSON 값 그대로 받아 서비스가 검사한다. DTO로 받으면 타입이 틀린 본문이 Jackson에서 먼저 실패해 틀린 항목을
 * {@code details.fields}에 모아 알릴 수 없다. 본문이 없으면 필수 항목이 모두 빠진 것으로 본다(400 {@code INVALID_INPUT}).
 * 본문이 JSON이 아니면 공통 {@code INVALID_INPUT}이다.
 */
@RestController
@RequestMapping("/api/v1/world-cups")
public class WorldCupResultController {

	private final WorldCupResultService service;

	WorldCupResultController(WorldCupResultService service) {
		this.service = service;
	}

	@PostMapping("/{worldCupId}/results")
	public ResponseEntity<WorldCupResultResponse> submit(@PathVariable String worldCupId,
			@RequestBody(required = false) JsonNode body, @AuthenticationPrincipal AuthenticatedAccount account) {
		return ResponseEntity.status(HttpStatus.ACCEPTED).body(this.service.submit(account, worldCupId, body));
	}

}
