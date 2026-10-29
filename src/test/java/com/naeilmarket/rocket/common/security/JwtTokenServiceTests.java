package com.naeilmarket.rocket.common.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 토큰 용도(typ)별 발급·검증, 만료, 서명 불일치를 단위로 확인한다.
 */
class JwtTokenServiceTests {

	private static final JwtProperties PROPERTIES = new JwtProperties("0123456789abcdef0123456789abcdef",
			Duration.ofMinutes(30), Duration.ofDays(14), Duration.ofMinutes(10));

	private final JwtTokenService service = new JwtTokenService(PROPERTIES);

	private final UUID accountId = UUID.randomUUID();

	@Test
	@DisplayName("accessToken은 sub·role·typ·iat·exp를 담고 유효 시간은 30분이다")
	void accessTokenClaims() {
		Jwt jwt = this.service.accessTokenDecoder()
			.decode(this.service.issueAccessToken(this.accountId, AccountRole.COMPANY));

		assertThat(jwt.getSubject()).isEqualTo(this.accountId.toString());
		assertThat(jwt.getClaimAsString("role")).isEqualTo("company");
		assertThat(jwt.getClaimAsString("typ")).isEqualTo("access");
		assertThat(jwt.getHeaders()).containsEntry("alg", "HS256");
		assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofMinutes(30));
		assertThat(JwtTokenService.toAccount(jwt))
			.isEqualTo(new AuthenticatedAccount(this.accountId, AccountRole.COMPANY));
	}

	@Test
	@DisplayName("refreshToken은 14일 동안 유효하고, refresh 검증만 통과하며 access 검증은 통과하지 못한다")
	void refreshTokenIsNotAccessToken() {
		String refreshToken = this.service.issueRefreshToken(this.accountId, AccountRole.CONSUMER);

		assertThat(this.service.verifyRefreshToken(refreshToken))
			.contains(new AuthenticatedAccount(this.accountId, AccountRole.CONSUMER));
		assertThatThrownBy(() -> this.service.accessTokenDecoder().decode(refreshToken))
			.isInstanceOf(JwtException.class);

		Clock thirteenDaysAgo = Clock.offset(Clock.systemUTC(), Duration.ofDays(-13));
		String stillValid = new JwtTokenService(PROPERTIES, thirteenDaysAgo).issueRefreshToken(this.accountId,
				AccountRole.CONSUMER);
		assertThat(this.service.verifyRefreshToken(stillValid)).isPresent();
	}

	@Test
	@DisplayName("accessToken·가입용 토큰·형식이 깨진 값은 refresh 검증을 통과하지 못한다")
	void otherTokensAreNotRefreshTokens() {
		assertThat(this.service.verifyRefreshToken(this.service.issueAccessToken(this.accountId, AccountRole.COMPANY)))
			.isEmpty();
		assertThat(this.service.verifyRefreshToken(this.service.issueSignupToken("kakao", "uid-1"))).isEmpty();
		assertThat(this.service.verifyRefreshToken(null)).isEmpty();
		assertThat(this.service.verifyRefreshToken("not-a-jwt")).isEmpty();
	}

	@Test
	@DisplayName("가입용 토큰은 provider·providerUid를 담고 10분 동안 유효하며, access 검증은 통과하지 못한다")
	void signupToken() {
		String token = this.service.issueSignupToken("kakao", "uid-1");

		assertThat(this.service.verifySignupToken(token)).contains(new JwtTokenService.SignupClaims("kakao", "uid-1"));
		assertThatThrownBy(() -> this.service.accessTokenDecoder().decode(token)).isInstanceOf(JwtException.class);
		assertThat(this.service.verifySignupToken(this.service.issueRefreshToken(this.accountId, AccountRole.CONSUMER)))
			.isEmpty();

		Clock elevenMinutesAgo = Clock.offset(Clock.systemUTC(), Duration.ofMinutes(-11));
		String expired = new JwtTokenService(PROPERTIES, elevenMinutesAgo).issueSignupToken("kakao", "uid-1");
		assertThat(this.service.verifySignupToken(expired)).isEmpty();
	}

	@Test
	@DisplayName("가입용 토큰은 provider·providerUid가 비면 만들지 않는다")
	void signupTokenRequiresProviderClaims() {
		assertThatThrownBy(() -> this.service.issueSignupToken("kakao", " "))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> this.service.issueSignupToken(null, "uid-1"))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("만료된 토큰은 거부한다")
	void rejectsExpiredTokens() {
		JwtTokenService past = new JwtTokenService(PROPERTIES,
				Clock.fixed(Instant.now().minus(Duration.ofDays(15)), ZoneOffset.UTC));
		String access = past.issueAccessToken(this.accountId, AccountRole.COMPANY);
		String refresh = past.issueRefreshToken(this.accountId, AccountRole.COMPANY);

		assertThatThrownBy(() -> this.service.accessTokenDecoder().decode(access)).isInstanceOf(JwtException.class);
		assertThat(this.service.verifyRefreshToken(refresh)).isEmpty();
	}

	@Test
	@DisplayName("다른 키로 서명한 토큰은 거부한다")
	void rejectsForeignSignature() {
		JwtTokenService other = new JwtTokenService(new JwtProperties("fedcba9876543210fedcba9876543210",
				Duration.ofMinutes(30), Duration.ofDays(14), Duration.ofMinutes(10)));

		assertThatThrownBy(() -> this.service.accessTokenDecoder()
			.decode(other.issueAccessToken(this.accountId, AccountRole.COMPANY))).isInstanceOf(JwtException.class);
		assertThat(this.service.verifyRefreshToken(other.issueRefreshToken(this.accountId, AccountRole.COMPANY)))
			.isEmpty();
	}

}
