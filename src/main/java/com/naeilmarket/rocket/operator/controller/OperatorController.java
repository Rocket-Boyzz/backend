package com.naeilmarket.rocket.operator.controller;

import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.AuthTokenIssuer;
import com.naeilmarket.rocket.common.security.AuthTokenIssuer.IssuedTokens;
import com.naeilmarket.rocket.operator.entity.Operator;
import com.naeilmarket.rocket.operator.service.OperatorLoginService;

/**
 * 운영자 API(API 명세서 §4). 운영자는 가입 없이 로그인만 한다(ADR-009).
 * 성공하면 accessToken은 본문으로, refreshToken은 HttpOnly 쿠키로 준다(ADR 2026-10-29-jwt-auth).
 */
@RestController
@RequestMapping("/api/v1/operators")
public class OperatorController {

	private final OperatorLoginService loginService;

	private final AuthTokenIssuer tokenIssuer;

	public OperatorController(OperatorLoginService loginService, AuthTokenIssuer tokenIssuer) {
		this.loginService = loginService;
		this.tokenIssuer = tokenIssuer;
	}

	@PostMapping("/login")
	public ResponseEntity<OperatorLoginResponse> login(@RequestBody OperatorLoginRequest request) {
		Operator operator = this.loginService.login(request.loginId(), request.password());
		IssuedTokens tokens = this.tokenIssuer.issue(operator.getId(), AccountRole.OPERATOR);
		return ResponseEntity.ok()
			.header(HttpHeaders.SET_COOKIE, tokens.refreshCookie().toString())
			.body(new OperatorLoginResponse(tokens.accessToken(), AuthTokenIssuer.TOKEN_TYPE,
					new OperatorSummary(operator.getId(), operator.getLoginId())));
	}

	public record OperatorLoginRequest(String loginId, String password) {

		// 요청 객체가 로그에 찍혀도 비밀번호 원문이 남지 않게 한다(API 명세서 §13).
		@Override
		public String toString() {
			return "OperatorLoginRequest[loginId=" + this.loginId + "]";
		}

	}

	/**
	 * 로그인 응답. 기업 응답의 {@code company} 대신 {@code operator}를 준다. refreshToken은 본문에 넣지 않는다.
	 */
	public record OperatorLoginResponse(String accessToken, String tokenType, OperatorSummary operator) {

	}

	public record OperatorSummary(UUID id, String loginId) {

	}

}
