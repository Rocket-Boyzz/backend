package com.naeilmarket.rocket.common.security;

import java.time.Duration;
import java.util.UUID;

import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import com.naeilmarket.rocket.common.config.JwtProperties;

/**
 * 로그인·가입 성공 때 주는 토큰 묶음과 refreshToken 쿠키(ADR 2026-10-29-jwt-auth).
 *
 * <p>accessToken은 응답 본문으로, refreshToken은 HttpOnly 쿠키로만 준다(본문에 넣지 않는다).
 * 쿠키 속성: HttpOnly, Secure, SameSite=Lax, Path=/api/v1/auth, Max-Age=refresh-ttl.
 * Path를 갱신·로그아웃 경로로 좁혀 다른 API 요청에는 쿠키가 실리지 않게 한다.
 */
@Component
public class AuthTokenIssuer {

	public static final String TOKEN_TYPE = "Bearer";

	public static final String REFRESH_COOKIE_NAME = "refreshToken";

	static final String REFRESH_COOKIE_PATH = "/api/v1/auth";

	private static final String SAME_SITE = "Lax";

	private final JwtTokenService tokens;

	private final Duration refreshTtl;

	public AuthTokenIssuer(JwtTokenService tokens, JwtProperties properties) {
		this.tokens = tokens;
		this.refreshTtl = properties.refreshTtl();
	}

	/**
	 * 새 accessToken과 refreshToken 쿠키를 만든다.
	 */
	public IssuedTokens issue(UUID accountId, AccountRole role) {
		String accessToken = this.tokens.issueAccessToken(accountId, role);
		String refreshToken = this.tokens.issueRefreshToken(accountId, role);
		return new IssuedTokens(accessToken, refreshCookie(refreshToken, this.refreshTtl));
	}

	/**
	 * refreshToken 쿠키를 지우는 Set-Cookie 값. 심을 때와 같은 이름·Path로 Max-Age=0을 보낸다.
	 */
	public ResponseCookie clearedRefreshCookie() {
		return refreshCookie("", Duration.ZERO);
	}

	private static ResponseCookie refreshCookie(String value, Duration maxAge) {
		return ResponseCookie.from(REFRESH_COOKIE_NAME, value)
			.httpOnly(true)
			.secure(true)
			.sameSite(SAME_SITE)
			.path(REFRESH_COOKIE_PATH)
			.maxAge(maxAge)
			.build();
	}

	/**
	 * @param accessToken 응답 본문에 넣을 accessToken
	 * @param refreshCookie 응답 Set-Cookie 헤더에 넣을 refreshToken 쿠키
	 */
	public record IssuedTokens(String accessToken, ResponseCookie refreshCookie) {

		// 토큰 원문이 로그에 남지 않게 한다.
		@Override
		public String toString() {
			return "IssuedTokens[***]";
		}

	}

}
