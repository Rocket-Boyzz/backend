package com.naeilmarket.rocket.common.security;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;

import com.naeilmarket.rocket.common.config.JwtProperties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 토큰 용도(typ)별 발급·검증, 만료, 서명 불일치를 단위로 확인한다.
 */
class JwtTokenServiceTests {

	private static final String SECRET = "0123456789abcdef0123456789abcdef";

	private static final JwtProperties PROPERTIES = new JwtProperties(SECRET, Duration.ofMinutes(30),
			Duration.ofDays(14), Duration.ofMinutes(10));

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

	@Test
	@DisplayName("발급한 토큰의 JOSE 헤더 typ은 JWT이고, 헤더 typ이 JWT인 토큰은 통과한다")
	void headerTypeJwtIsAccepted() throws Exception {
		Jwt jwt = this.service.accessTokenDecoder()
			.decode(this.service.issueAccessToken(this.accountId, AccountRole.COMPANY));
		assertThat(jwt.getHeaders()).containsEntry("typ", "JWT");

		assertThat(this.service.accessTokenDecoder().decode(signHs256(validAccessClaims().build(), JOSEObjectType.JWT)))
			.isNotNull();
	}

	@Test
	@DisplayName("JOSE 헤더 typ이 at+jwt인 토큰은 거부한다")
	void rejectsAtJwtHeaderType() throws Exception {
		String token = signHs256(validAccessClaims().build(), new JOSEObjectType("at+jwt"));

		assertThatThrownBy(() -> this.service.accessTokenDecoder().decode(token)).isInstanceOf(JwtException.class);
	}

	// JwtTypeValidator.jwt()는 헤더 typ이 없는 토큰을 허용한다(Spring Security 7.1 기본 동작, RFC 7515에서 typ은 선택).
	// 서명·exp·typ 클레임 검증은 그대로 거치므로 받아들인다.
	@Test
	@DisplayName("JOSE 헤더 typ이 없는 토큰은 Spring 기본 동작대로 통과한다")
	void acceptsMissingHeaderType() throws Exception {
		String token = signHs256(validAccessClaims().build(), null);

		assertThat(this.service.accessTokenDecoder().decode(token).getHeaders()).doesNotContainKey("typ");
	}

	@Test
	@DisplayName("서명 없는 토큰(alg none)은 거부한다")
	void rejectsUnsignedToken() {
		String token = new PlainJWT(validAccessClaims().build()).serialize();

		assertThatThrownBy(() -> this.service.accessTokenDecoder().decode(token)).isInstanceOf(JwtException.class);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("otherMacAlgorithms")
	@DisplayName("같은 키라도 HS256이 아닌 HMAC 알고리즘(HS384·HS512)으로 서명한 토큰은 거부한다")
	void rejectsOtherMacAlgorithms(JWSAlgorithm algorithm) throws Exception {
		// HS512는 키가 64바이트 이상이어야 서명할 수 있어, 64바이트 키를 쓰는 서비스로 확인한다.
		String longSecret = SECRET + SECRET;
		JwtTokenService longKeyService = new JwtTokenService(new JwtProperties(longSecret, Duration.ofMinutes(30),
				Duration.ofDays(14), Duration.ofMinutes(10)));
		byte[] key = longSecret.getBytes(StandardCharsets.UTF_8);

		assertThat(longKeyService.accessTokenDecoder()
			.decode(sign(validAccessClaims().build(), JWSAlgorithm.HS256, new MACSigner(key)))).isNotNull();
		String token = sign(validAccessClaims().build(), algorithm, new MACSigner(key));
		assertThatThrownBy(() -> longKeyService.accessTokenDecoder().decode(token)).isInstanceOf(JwtException.class);
	}

	static Stream<JWSAlgorithm> otherMacAlgorithms() {
		return Stream.of(JWSAlgorithm.HS384, JWSAlgorithm.HS512);
	}

	@Test
	@DisplayName("RSA 키(RS256)로 서명한 토큰은 거부한다")
	void rejectsRsaSignedToken() throws Exception {
		KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
		generator.initialize(2048);
		RSAPrivateKey privateKey = (RSAPrivateKey) generator.generateKeyPair().getPrivate();
		String token = sign(validAccessClaims().build(), JWSAlgorithm.RS256, new RSASSASigner(privateKey));

		assertThatThrownBy(() -> this.service.accessTokenDecoder().decode(token)).isInstanceOf(JwtException.class);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidAccessClaims")
	@DisplayName("서버 키로 서명했어도 클레임이 규칙에 맞지 않으면 거부한다")
	void rejectsInvalidClaims(String description, UnaryOperator<JWTClaimsSet.Builder> change) throws Exception {
		String token = signHs256(change.apply(validAccessClaims()).build(), JOSEObjectType.JWT);

		assertThatThrownBy(() -> this.service.accessTokenDecoder().decode(token)).isInstanceOf(JwtException.class);
		assertThat(this.service.verifyRefreshToken(token)).isEmpty();
	}

	private static Arguments claimChange(String description, UnaryOperator<JWTClaimsSet.Builder> change) {
		return Arguments.of(description, change);
	}

	static Stream<Arguments> invalidAccessClaims() {
		Date inFiveMinutes = Date.from(Instant.now().plus(Duration.ofMinutes(5)));
		return Stream.of(claimChange("exp 없음", (claims) -> claims.expirationTime(null)),
				claimChange("typ 클레임 없음", (claims) -> claims.claim("typ", null)),
				claimChange("알 수 없는 role", (claims) -> claims.claim("role", "admin")),
				claimChange("role 없음", (claims) -> claims.claim("role", null)),
				claimChange("uuid가 아닌 sub", (claims) -> claims.subject("12345")),
				claimChange("sub 없음", (claims) -> claims.subject(null)),
				claimChange("nbf가 미래", (claims) -> claims.notBeforeTime(inFiveMinutes)));
	}

	/**
	 * 서버 키(HS256)로 직접 서명한다. 발급 코드를 거치지 않는 토큰을 만들 때 쓴다.
	 * @param type JOSE 헤더 typ. {@code null}이면 넣지 않는다
	 */
	private static String signHs256(JWTClaimsSet claims, JOSEObjectType type) throws JOSEException {
		JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.HS256).type(type).build();
		SignedJWT jwt = new SignedJWT(header, claims);
		jwt.sign(new MACSigner(SECRET.getBytes(StandardCharsets.UTF_8)));
		return jwt.serialize();
	}

	private static String sign(JWTClaimsSet claims, JWSAlgorithm algorithm, JWSSigner signer)
			throws JOSEException {
		SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(algorithm).type(JOSEObjectType.JWT).build(), claims);
		jwt.sign(signer);
		return jwt.serialize();
	}

	/**
	 * 정상 accessToken과 같은 클레임. 테스트마다 하나씩 빼거나 바꾼다.
	 */
	private JWTClaimsSet.Builder validAccessClaims() {
		Instant now = Instant.now();
		return new JWTClaimsSet.Builder().subject(this.accountId.toString())
			.claim("role", "company")
			.claim("typ", "access")
			.issueTime(Date.from(now))
			.expirationTime(Date.from(now.plus(Duration.ofMinutes(5))));
	}

}
