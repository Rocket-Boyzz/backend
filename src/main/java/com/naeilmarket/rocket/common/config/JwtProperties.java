package com.naeilmarket.rocket.common.config;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * JWT 설정({@code rocket.jwt.*}). 서명 키는 환경변수 JWT_SECRET에서 받는다(ADR-018).
 *
 * <p>HS256은 키가 256비트(32바이트)보다 짧으면 안전하지 않아, 짧거나 비었으면 여기서 예외를 던져
 * 애플리케이션이 기동하지 않게 한다. 예외 메시지에 키 값을 넣지 않는다.
 *
 * @param secret 서명 키. UTF-8 바이트를 그대로 키로 쓴다
 * @param accessTtl accessToken 유효 시간
 * @param refreshTtl refreshToken 유효 시간(쿠키 Max-Age와 같다)
 * @param signupTtl 소비자 가입용 토큰 유효 시간
 */
@ConfigurationProperties(prefix = "rocket.jwt")
public record JwtProperties(String secret, Duration accessTtl, Duration refreshTtl, Duration signupTtl) {

	static final int MIN_SECRET_BYTES = 32;

	public JwtProperties {
		if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
			throw new IllegalStateException(
					"rocket.jwt.secret (JWT_SECRET) must be at least " + MIN_SECRET_BYTES + " bytes");
		}
		requirePositive(accessTtl, "rocket.jwt.access-ttl");
		requirePositive(refreshTtl, "rocket.jwt.refresh-ttl");
		requirePositive(signupTtl, "rocket.jwt.signup-ttl");
	}

	public byte[] secretBytes() {
		return this.secret.getBytes(StandardCharsets.UTF_8);
	}

	private static void requirePositive(Duration ttl, String name) {
		if (ttl == null || ttl.isZero() || ttl.isNegative()) {
			throw new IllegalStateException(name + " must be a positive duration");
		}
	}

	// 설정 객체가 로그·오류 보고서에 찍혀도 서명 키가 남지 않게 한다.
	@Override
	public String toString() {
		return "JwtProperties[accessTtl=" + this.accessTtl + ", refreshTtl=" + this.refreshTtl + ", signupTtl="
				+ this.signupTtl + "]";
	}

}
