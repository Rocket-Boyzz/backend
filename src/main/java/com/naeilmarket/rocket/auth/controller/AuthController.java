package com.naeilmarket.rocket.auth.controller;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.auth.service.TokenRefreshService;
import com.naeilmarket.rocket.common.security.AuthTokenIssuer;

/**
 * 토큰 갱신·로그아웃(ADR-008, ADR 2026-10-29-jwt-auth). 둘 다 accessToken 없이 부른다.
 * refreshToken 쿠키는 Path=/api/v1/auth라 이 경로에만 실려 온다.
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

	private final TokenRefreshService refreshService;

	private final AuthTokenIssuer tokenIssuer;

	public AuthController(TokenRefreshService refreshService, AuthTokenIssuer tokenIssuer) {
		this.refreshService = refreshService;
		this.tokenIssuer = tokenIssuer;
	}

	/**
	 * 쿠키의 refreshToken으로 accessToken만 새로 준다. 쿠키는 다시 심지 않는다.
	 */
	@PostMapping("/refresh")
	public AccessTokenResponse refresh(
			@CookieValue(name = AuthTokenIssuer.REFRESH_COOKIE_NAME, required = false) String refreshToken) {
		return new AccessTokenResponse(this.refreshService.refresh(refreshToken), AuthTokenIssuer.TOKEN_TYPE);
	}

	/**
	 * 서버에는 지울 상태가 없다. refreshToken 쿠키를 지우고 204를 돌려준다. accessToken은 브라우저가 지운다.
	 */
	@PostMapping("/logout")
	public ResponseEntity<Void> logout() {
		return ResponseEntity.noContent()
			.header(HttpHeaders.SET_COOKIE, this.tokenIssuer.clearedRefreshCookie().toString())
			.build();
	}

	public record AccessTokenResponse(String accessToken, String tokenType) {

	}

}
