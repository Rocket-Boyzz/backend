package com.naeilmarket.rocket.ideaanalysis.controller;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.web.RequestIdFilter;
import com.naeilmarket.rocket.ideaanalysis.dto.IdeaAnalysisAcceptedResponse;
import com.naeilmarket.rocket.ideaanalysis.dto.IdeaAnalysisRequest;
import com.naeilmarket.rocket.ideaanalysis.service.IdeaAnalysisService;

/**
 * 1차 아이디어 분석 API(API 명세서 §6). 기업만 부른다(경로 규칙 {@code /idea-analyses/**}). 202로 접수하고 결과는
 * {@code GET /api/v1/ai-jobs/{jobId}}로 조회한다(공통 ADR-013). 네이버 조회는 작업 조회 때 backend가 이어서 한다.
 */
@RestController
@RequestMapping("/api/v1/idea-analyses")
public class IdeaAnalysisController {

	private final IdeaAnalysisService service;

	public IdeaAnalysisController(IdeaAnalysisService service) {
		this.service = service;
	}

	// 본문이 없으면 한 줄 소개가 빠진 것으로 본다.
	@PostMapping
	public ResponseEntity<IdeaAnalysisAcceptedResponse> submit(@RequestBody(required = false) IdeaAnalysisRequest body,
			HttpServletRequest request, @AuthenticationPrincipal AuthenticatedAccount account) {
		IdeaAnalysisAcceptedResponse accepted = this.service.submit(account, body,
				RequestIdFilter.currentRequestId(request));
		return ResponseEntity.status(HttpStatus.ACCEPTED).body(accepted);
	}

}
