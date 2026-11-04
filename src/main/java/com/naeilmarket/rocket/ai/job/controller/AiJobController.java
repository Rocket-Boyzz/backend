package com.naeilmarket.rocket.ai.job.controller;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.ai.job.dto.AiJobResponse;
import com.naeilmarket.rocket.ai.job.service.AiJobService;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.web.RequestIdFilter;

/**
 * AI 작업 조회 API(API 명세서 §12). 기업만 부른다(경로 규칙 {@code /ai-jobs/**}). 작업을 만든 기업인지는 서비스가 토큰의 기업 ID와 저장된
 * 작업의 기업 ID로 확인한다.
 */
@RestController
@RequestMapping("/api/v1/ai-jobs")
public class AiJobController {

	private final AiJobService service;

	public AiJobController(AiJobService service) {
		this.service = service;
	}

	// jobId는 문자열로 받는다. AI 서버를 부르기 전에 보관소에 있는 작업인지 먼저 확인하므로 형식이 이상한 ID는 AI에 가지 않고 404다.
	@GetMapping("/{jobId}")
	public AiJobResponse get(@PathVariable String jobId, @AuthenticationPrincipal AuthenticatedAccount account,
			HttpServletRequest request) {
		return AiJobResponse.from(this.service.get(account, jobId, RequestIdFilter.currentRequestId(request)));
	}

}
