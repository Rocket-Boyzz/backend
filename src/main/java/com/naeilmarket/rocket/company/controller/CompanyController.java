package com.naeilmarket.rocket.company.controller;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.AuthTokenIssuer;
import com.naeilmarket.rocket.common.security.AuthTokenIssuer.IssuedTokens;
import com.naeilmarket.rocket.company.dto.BizNoCheckRequest;
import com.naeilmarket.rocket.company.dto.BizNoCheckResponse;
import com.naeilmarket.rocket.company.dto.CompanyAuthResponse;
import com.naeilmarket.rocket.company.dto.CompanyLoginRequest;
import com.naeilmarket.rocket.company.dto.CompanySignupRequest;
import com.naeilmarket.rocket.company.dto.CompanySummary;
import com.naeilmarket.rocket.company.entity.BizRegNo;
import com.naeilmarket.rocket.company.entity.Company;
import com.naeilmarket.rocket.company.service.CompanyLoginService;
import com.naeilmarket.rocket.company.service.CompanySignupService;

/**
 * 기업 계정 API(API 명세서 §4). 가입·로그인은 비회원이 부른다.
 * 성공하면 accessToken은 본문으로, refreshToken은 HttpOnly 쿠키로 준다(ADR 2026-10-29-jwt-auth).
 */
@RestController
@RequestMapping("/api/v1/companies")
public class CompanyController {

	private final CompanySignupService signupService;

	private final CompanyLoginService loginService;

	private final AuthTokenIssuer tokenIssuer;

	public CompanyController(CompanySignupService signupService, CompanyLoginService loginService,
			AuthTokenIssuer tokenIssuer) {
		this.signupService = signupService;
		this.loginService = loginService;
		this.tokenIssuer = tokenIssuer;
	}

	/**
	 * 기업 계정을 만들고 201을 돌려준다. 가입 직후 로그인 상태가 된다(PoC).
	 * 입력 검증은 항목별 오류 코드가 정해져 있어 Bean Validation이 아니라 서비스에서 한다.
	 * 가입은 로그인이 아니라서 lastLoginAt은 비워 둔다.
	 */
	@PostMapping
	public ResponseEntity<CompanyAuthResponse> signUp(@RequestBody CompanySignupRequest request) {
		Company company = this.signupService.signUp(request.name(), request.bizRegNo(), request.loginId(),
				request.password(), request.passwordConfirm());
		return respond(HttpStatus.CREATED, company);
	}

	/**
	 * 가입 1단계: 회사명과 사업자등록번호(형식·검증 숫자·중복)를 확인한다(ROC-108). 계정은 만들지 않는다.
	 * 가입할 수 없으면 가입 API와 같은 오류 코드로 거부하므로, 성공 응답의 available은 언제나 true다.
	 */
	@PostMapping("/bizno-check")
	public BizNoCheckResponse checkBizRegNo(@RequestBody BizNoCheckRequest request) {
		String digits = this.signupService.checkBizRegNo(request.name(), request.bizRegNo());
		return new BizNoCheckResponse(true, BizRegNo.mask(digits));
	}

	@PostMapping("/login")
	public ResponseEntity<CompanyAuthResponse> login(@RequestBody CompanyLoginRequest request) {
		Company company = this.loginService.login(request.loginId(), request.password());
		return respond(HttpStatus.OK, company);
	}

	private ResponseEntity<CompanyAuthResponse> respond(HttpStatus status, Company company) {
		IssuedTokens tokens = this.tokenIssuer.issue(company.getId(), AccountRole.COMPANY);
		return ResponseEntity.status(status)
			.header(HttpHeaders.SET_COOKIE, tokens.refreshCookie().toString())
			.body(new CompanyAuthResponse(tokens.accessToken(), AuthTokenIssuer.TOKEN_TYPE,
					CompanySummary.from(company)));
	}

}
