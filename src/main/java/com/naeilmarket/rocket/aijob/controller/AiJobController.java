package com.naeilmarket.rocket.aijob.controller;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.aijob.dto.AiJobResponse;
import com.naeilmarket.rocket.aijob.service.AiJobService;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.web.RequestIdFilter;

/**
 * AI 작업 조회 API(API 명세서 §12). 기업만 부른다(경로 규칙 {@code /ai-jobs/**}). 자사 작업인지는 서비스가 토큰의 기업 ID로 확인한다.
 * jobId는 문자열로 받아 모양이 틀려도 404 {@code JOB_NOT_FOUND}로 응답한다.
 */
@RestController
@RequestMapping("/api/v1/ai-jobs")
public class AiJobController {

	private final AiJobService service;

	public AiJobController(AiJobService service) {
		this.service = service;
	}

	@GetMapping("/{jobId}")
	public AiJobResponse find(@PathVariable String jobId, HttpServletRequest request,
			@AuthenticationPrincipal AuthenticatedAccount account) {
		return AiJobResponse.from(this.service.find(account, jobId, RequestIdFilter.currentRequestId(request)));
	}

}
