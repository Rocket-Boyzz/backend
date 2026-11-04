package com.naeilmarket.rocket.introdraft.controller;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.aijob.dto.AiJobAcceptedResponse;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.web.RequestIdFilter;
import com.naeilmarket.rocket.introdraft.dto.IntroDraftRequest;
import com.naeilmarket.rocket.introdraft.service.IntroDraftService;

/**
 * 상품 설명 초안 생성 API(API 명세서 §6). 기업만 부른다(경로 규칙 {@code /intro-drafts/**}). 202로 접수하고 결과는
 * {@code GET /api/v1/ai-jobs/{jobId}}로 조회한다(공통 ADR-013). 입력 검증은 항목별 오류 코드가 정해져 있어 서비스에서 한다.
 */
@RestController
@RequestMapping("/api/v1/intro-drafts")
public class IntroDraftController {

	private final IntroDraftService service;

	public IntroDraftController(IntroDraftService service) {
		this.service = service;
	}

	// 본문이 없으면 모든 필수값이 빠진 것으로 본다.
	@PostMapping
	public ResponseEntity<AiJobAcceptedResponse> submit(@RequestBody(required = false) IntroDraftRequest body,
			HttpServletRequest request, @AuthenticationPrincipal AuthenticatedAccount account) {
		AiJobAcceptedResponse accepted = AiJobAcceptedResponse
			.from(this.service.submit(account, body, RequestIdFilter.currentRequestId(request)));
		return ResponseEntity.status(HttpStatus.ACCEPTED).body(accepted);
	}

}
