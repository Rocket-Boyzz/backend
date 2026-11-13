package com.naeilmarket.rocket.support;

import java.util.List;

import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * refreshToken 쿠키의 Set-Cookie 속성(ADR 2026-10-29-jwt-auth)을 확인한다.
 * 속성 값은 코드 상수가 아니라 결정 문서에서 옮겨 고정한다.
 */
public final class RefreshCookieAssertions {

	private static final String COOKIE_NAME = "refreshToken";

	private static final long FOURTEEN_DAYS_SECONDS = 14L * 24 * 60 * 60;

	private RefreshCookieAssertions() {
	}

	/**
	 * refreshToken 쿠키가 HttpOnly·Secure·SameSite=Lax·Path=/api/v1/auth·Max-Age 14일로 하나만 심겼는지 확인하고 값을
	 * 돌려준다.
	 */
	public static String assertRefreshCookieIssued(MockHttpServletResponse response) {
		String header = singleRefreshCookieHeader(response);
		assertCommonAttributes(header);
		assertThat(header).contains("; Max-Age=" + FOURTEEN_DAYS_SECONDS + ";");
		String value = header.substring((COOKIE_NAME + "=").length(), header.indexOf(';'));
		assertThat(value).isNotBlank();
		return value;
	}

	/**
	 * refreshToken 쿠키를 지우는 Set-Cookie(같은 Path, Max-Age=0, 빈 값)인지 확인한다.
	 */
	public static void assertRefreshCookieCleared(MockHttpServletResponse response) {
		String header = singleRefreshCookieHeader(response);
		assertThat(header).startsWith(COOKIE_NAME + "=;");
		assertCommonAttributes(header);
		assertThat(header).contains("; Max-Age=0;");
	}

	public static void assertNoCookieSet(MockHttpServletResponse response) {
		assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
	}

	private static String singleRefreshCookieHeader(MockHttpServletResponse response) {
		List<String> headers = response.getHeaders(HttpHeaders.SET_COOKIE);
		assertThat(headers).hasSize(1);
		String header = headers.get(0);
		assertThat(header).startsWith(COOKIE_NAME + "=");
		return header;
	}

	private static void assertCommonAttributes(String header) {
		assertThat(header).contains("; Path=/api/v1/auth;")
			.contains("; HttpOnly")
			.contains("; Secure")
			.contains("; SameSite=Lax");
	}

}
