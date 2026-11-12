package com.naeilmarket.rocket.worldcup.controller;

import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.databind.JsonNode;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.worldcup.dto.CompanyWorldCupItem;
import com.naeilmarket.rocket.worldcup.dto.CompanyWorldCupListResponse;
import com.naeilmarket.rocket.worldcup.dto.WorldCupCandidateListResponse;
import com.naeilmarket.rocket.worldcup.dto.WorldCupRankingResponse;
import com.naeilmarket.rocket.worldcup.service.CompanyWorldCupCandidateService;
import com.naeilmarket.rocket.worldcup.service.CompanyWorldCupCandidateService.CandidatePage;
import com.naeilmarket.rocket.worldcup.service.CompanyWorldCupService;
import com.naeilmarket.rocket.worldcup.service.CompanyWorldCupService.WorldCupPage;
import com.naeilmarket.rocket.worldcup.service.WorldCupRankingService;

/**
 * 기업 상품 월드컵 API(ROC-287, 공통 ADR-070 제안, ADR 2026-11-12-company-world-cup-api). 기업만 부른다(경로 규칙
 * {@code /company/**}). 기업은 토큰으로만 정하고 경로·쿼리·본문에 기업 ID를 받지 않는다.
 *
 * <p>
 * 숫자·ID 파라미터도 문자열로 받는다. 형식 오류(400)를 기업 상태(403) 뒤에 알리고 틀린 항목을 {@code details.fields}에 모으기 위해서다.
 * 등록 본문은 JSON 값 그대로 받아 서비스가 검사한다(DTO로 받으면 타입이 틀린 본문이 Jackson에서 먼저 실패해 항목별 오류를 모을 수 없다).
 * {@code Idempotency-Key} 헤더는 여기서 읽지 않고 서비스가 기업 상태 확인 뒤에 읽는다({@code @RequestHeader}로 받으면 헤더 오류가
 * 기업 상태(403)보다 먼저 나가고 방화벽이 거부한 값은 500이 된다). 같은 키의 재요청도 처음과 같은 201과 같은 본문이다.
 */
@RestController
@RequestMapping("/api/v1/company")
public class CompanyWorldCupController {

	private final CompanyWorldCupCandidateService candidateService;

	private final CompanyWorldCupService service;

	private final WorldCupRankingService rankingService;

	CompanyWorldCupController(CompanyWorldCupCandidateService candidateService, CompanyWorldCupService service,
			WorldCupRankingService rankingService) {
		this.candidateService = candidateService;
		this.service = service;
		this.rankingService = rankingService;
	}

	@GetMapping("/world-cup-candidates")
	public WorldCupCandidateListResponse candidates(@RequestParam(required = false) String type,
			@RequestParam(required = false) String categoryId, @RequestParam(required = false) String keyword,
			@RequestParam(required = false) String cursor, @RequestParam(required = false) String size,
			@AuthenticationPrincipal AuthenticatedAccount account) {
		CandidatePage page = this.candidateService.list(account, type, categoryId, keyword, cursor, size);
		return new WorldCupCandidateListResponse(page.items(), page.nextCursor());
	}

	// 본문이 없으면 필수 항목이 모두 빠진 것으로 본다(400 INVALID_INPUT). JSON이 아니면 공통 INVALID_INPUT이다.
	@PostMapping("/world-cups")
	public ResponseEntity<CompanyWorldCupItem> create(@RequestBody(required = false) JsonNode body,
			HttpServletRequest request, @AuthenticationPrincipal AuthenticatedAccount account) {
		return ResponseEntity.status(HttpStatus.CREATED)
			.body(this.service.create(account, body, IdempotencyService.header(request)));
	}

	@GetMapping("/world-cups")
	public CompanyWorldCupListResponse list(@RequestParam(required = false) String cursor,
			@RequestParam(required = false) String size, @AuthenticationPrincipal AuthenticatedAccount account) {
		WorldCupPage page = this.service.list(account, cursor, size);
		return new CompanyWorldCupListResponse(page.items(), page.nextCursor());
	}

	@PostMapping("/world-cups/{worldCupId}/close")
	public CompanyWorldCupItem close(@PathVariable String worldCupId,
			@AuthenticationPrincipal AuthenticatedAccount account) {
		return this.service.close(account, worldCupId);
	}

	/** 자사 월드컵의 우승 랭킹(ROC-290). 닫힌 월드컵도 볼 수 있고, 다른 기업·운영자의 월드컵은 403이다. */
	@GetMapping("/world-cups/{worldCupId}/ranking")
	public WorldCupRankingResponse ranking(@PathVariable String worldCupId,
			@AuthenticationPrincipal AuthenticatedAccount account) {
		return this.rankingService.forCompany(account, worldCupId);
	}

}
