package com.naeilmarket.rocket.insight.controller;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.databind.JsonNode;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.web.RequestIdFilter;
import com.naeilmarket.rocket.insight.dto.InsightAcceptedResponse;
import com.naeilmarket.rocket.insight.dto.InsightHistoryResponse;
import com.naeilmarket.rocket.insight.service.InsightHistoryService;
import com.naeilmarket.rocket.insight.service.InsightService;

/**
 * AI 인사이트 접수와 저장된 생성 기록 목록·상세 API(API 명세서 §11, ROC-230). 기업만 부른다(경로 규칙 {@code /company/**}). 자사 상품인지는 서비스가 토큰의 기업 ID와
 * {@code product.companyId}로 확인한다. 결과는 작업 조회({@code GET /ai-jobs/{jobId}})로 받는다.
 */
@RestController
@RequestMapping("/api/v1/company/products")
public class InsightController {

	private final InsightService service;

	private final InsightHistoryService history;

	public InsightController(InsightService service, InsightHistoryService history) {
		this.service = service;
		this.history = history;
	}

	// 본문은 JSON 값 그대로 받아 서비스가 소유 확인 뒤에 검사한다. DTO로 받으면 from·to 타입이 틀린 본문이 Jackson에서 먼저 실패해
	// 404·403보다 400이 앞선다. 본문이 없으면 from·to를 모두 생략한 것으로 본다. JSON이 아니면 공통 INVALID_INPUT이다.
	@PostMapping("/{productId}/insights")
	@ResponseStatus(HttpStatus.ACCEPTED)
	public InsightAcceptedResponse submit(@PathVariable UUID productId, @RequestBody(required = false) JsonNode body,
			@AuthenticationPrincipal AuthenticatedAccount account, HttpServletRequest request) {
		return this.service.submit(account, productId, body, RequestIdFilter.currentRequestId(request));
	}

	/** 저장된 생성 기록 목록(ROC-230). AI를 부르지 않는다. */
	@GetMapping("/{productId}/insights")
	public InsightHistoryResponse history(@PathVariable UUID productId, @RequestParam(required = false) String from,
			@RequestParam(required = false) String to, @AuthenticationPrincipal AuthenticatedAccount account) {
		return this.history.list(account, productId, from, to);
	}

	/** 저장된 리포트 하나의 결과(ROC-230). 작업 조회 응답의 {@code result}와 같은 모양이다. */
	@GetMapping("/{productId}/insights/{insightId}")
	public JsonNode historyDetail(@PathVariable UUID productId, @PathVariable UUID insightId,
			@AuthenticationPrincipal AuthenticatedAccount account) {
		return this.history.detail(account, productId, insightId);
	}

}
