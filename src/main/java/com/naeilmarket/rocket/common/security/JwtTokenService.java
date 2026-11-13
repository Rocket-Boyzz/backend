package com.naeilmarket.rocket.common.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtTypeValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import com.naeilmarket.rocket.common.config.JwtProperties;

/**
 * JWT 발급·검증(ADR 2026-10-29-jwt-auth). HS256, 키는 {@link JwtProperties#secret()}.
 *
 * <p>클레임: {@code sub}(계정 ID uuid), {@code role}(consumer·company·operator),
 * {@code typ}(access·refresh·signup), {@code iat}, {@code exp}. 가입용 토큰은 계정이 아직 없어
 * {@code sub}·{@code role} 대신 {@code provider}·{@code providerUid}를 담는다.
 * 용도마다 검증기를 따로 두어 refresh·signup 토큰을 Authorization 헤더에 넣으면 거부된다.
 *
 * <p>검증 실패 이유(예외 클래스 이름)는 DEBUG 로그에만 남기고 응답에는 쓰지 않는다. 토큰 원문은 로그에 남기지 않는다.
 */
public class JwtTokenService {

	static final String CLAIM_ROLE = "role";

	static final String CLAIM_TYPE = "typ";

	static final String CLAIM_PROVIDER = "provider";

	static final String CLAIM_PROVIDER_UID = "providerUid";

	static final String TYPE_ACCESS = "access";

	static final String TYPE_REFRESH = "refresh";

	static final String TYPE_SIGNUP = "signup";

	private static final Logger logger = LoggerFactory.getLogger(JwtTokenService.class);

	private static final MacAlgorithm ALGORITHM = MacAlgorithm.HS256;

	private final JwtProperties properties;

	private final Clock clock;

	private final JwtEncoder encoder;

	private final JwtDecoder accessDecoder;

	private final JwtDecoder refreshDecoder;

	private final JwtDecoder signupDecoder;

	private final JwtDecoder accessOrSignupDecoder;

	public JwtTokenService(JwtProperties properties) {
		this(properties, Clock.systemUTC());
	}

	/**
	 * 발급·만료 확인에 쓸 시계를 지정한다. 테스트에서 이미 만료된 토큰을 만들 때 쓴다.
	 */
	public JwtTokenService(JwtProperties properties, Clock clock) {
		this.properties = properties;
		this.clock = clock;
		SecretKey key = new SecretKeySpec(properties.secretBytes(), "HmacSHA256");
		this.encoder = NimbusJwtEncoder.withSecretKey(key).algorithm(ALGORITHM).build();
		this.accessDecoder = decoder(key, TYPE_ACCESS, accountClaimsValidator());
		this.refreshDecoder = decoder(key, TYPE_REFRESH, accountClaimsValidator());
		this.signupDecoder = decoder(key, TYPE_SIGNUP, signupClaimsValidator());
		this.accessOrSignupDecoder = this::decodeAccessOrSignup;
	}

	public String issueAccessToken(UUID accountId, AccountRole role) {
		return encode(accountClaims(accountId, role, TYPE_ACCESS, this.properties.accessTtl()));
	}

	public String issueRefreshToken(UUID accountId, AccountRole role) {
		return encode(accountClaims(accountId, role, TYPE_REFRESH, this.properties.refreshTtl()));
	}

	/**
	 * 소비자 가입용 토큰. OAuth 확인 뒤 아직 계정이 없는 소비자에게 준다(ADR 2026-10-29-consumer-signup-flow).
	 * @param provider OAuth 제공자 코드(kakao·naver·google)
	 * @param providerUid 제공자가 준 고유 ID
	 */
	public String issueSignupToken(String provider, String providerUid) {
		if (isBlank(provider) || isBlank(providerUid)) {
			throw new IllegalArgumentException("provider and providerUid must not be blank");
		}
		JwtClaimsSet.Builder claims = baseClaims(TYPE_SIGNUP, this.properties.signupTtl())
			.claim(CLAIM_PROVIDER, provider)
			.claim(CLAIM_PROVIDER_UID, providerUid);
		return encode(claims);
	}

	/**
	 * Authorization 헤더 검증용 디코더. typ이 access가 아니면 거부한다.
	 */
	public JwtDecoder accessTokenDecoder() {
		return this.accessDecoder;
	}

	/**
	 * 가입 완료 경로(PUT /consumers/me/profile)의 Authorization 헤더 검증용 디코더. accessToken과 가입용 토큰을 받는다
	 * (ADR 2026-10-29-oauth-social-login). 다른 경로는 {@link #accessTokenDecoder()}만 쓴다.
	 */
	public JwtDecoder accessOrSignupTokenDecoder() {
		return this.accessOrSignupDecoder;
	}

	/**
	 * refreshToken을 검증한다. 만료·서명 불일치·형식 오류·typ 불일치면 빈 값.
	 */
	public Optional<AuthenticatedAccount> verifyRefreshToken(String token) {
		return decode(this.refreshDecoder, token, TYPE_REFRESH).map(JwtTokenService::toAccount);
	}

	/**
	 * 가입용 토큰을 검증한다. 만료·서명 불일치·형식 오류·typ 불일치면 빈 값.
	 */
	public Optional<SignupClaims> verifySignupToken(String token) {
		return decode(this.signupDecoder, token, TYPE_SIGNUP).map(JwtTokenService::toSignupClaims);
	}

	/**
	 * 검증을 마친 access·refresh 토큰에서 주체를 꺼낸다. 검증기가 sub·role 형식을 이미 확인했다.
	 */
	public static AuthenticatedAccount toAccount(Jwt jwt) {
		return new AuthenticatedAccount(UUID.fromString(jwt.getSubject()),
				AccountRole.fromCode(jwt.getClaimAsString(CLAIM_ROLE)).orElseThrow());
	}

	/**
	 * 검증을 마친 토큰이 가입용 토큰이면 {@code true}. {@link #accessOrSignupTokenDecoder()}가 돌려준 토큰을 나눌 때 쓴다.
	 */
	public static boolean isSignupToken(Jwt jwt) {
		return TYPE_SIGNUP.equals(jwt.getClaimAsString(CLAIM_TYPE));
	}

	/**
	 * 검증을 마친 가입용 토큰에서 OAuth 확인 결과를 꺼낸다. 검증기가 provider·providerUid가 있는지 이미 확인했다.
	 */
	public static SignupClaims toSignupClaims(Jwt jwt) {
		return new SignupClaims(jwt.getClaimAsString(CLAIM_PROVIDER), jwt.getClaimAsString(CLAIM_PROVIDER_UID));
	}

	/**
	 * accessToken으로 먼저 검증하고, 실패하면 가입용 토큰으로 검증한다. 둘 다 실패하면 가입용 토큰 검증의 예외를 던진다
	 * (어느 쪽이든 응답은 같은 401이다).
	 */
	private Jwt decodeAccessOrSignup(String token) {
		try {
			return this.accessDecoder.decode(token);
		}
		catch (JwtException ex) {
			return this.signupDecoder.decode(token);
		}
	}

	private Optional<Jwt> decode(JwtDecoder decoder, String token, String type) {
		if (isBlank(token)) {
			return Optional.empty();
		}
		try {
			return Optional.of(decoder.decode(token));
		}
		catch (JwtException ex) {
			// 예외 메시지 대신 클래스 이름만 남긴다(ROC-106). BadJwtException: 형식·서명 오류,
			// JwtValidationException: 만료·typ 등 클레임 검증 실패. 메시지 문구는 라이브러리 버전마다 바뀌어
			// 토큰 헤더 값 등이 섞일 수 있다.
			logger.debug("Rejected {} token: {}", type, ex.getClass().getSimpleName());
			return Optional.empty();
		}
	}

	private JwtClaimsSet.Builder accountClaims(UUID accountId, AccountRole role, String type, Duration ttl) {
		return baseClaims(type, ttl).subject(accountId.toString()).claim(CLAIM_ROLE, role.code());
	}

	private JwtClaimsSet.Builder baseClaims(String type, Duration ttl) {
		// JWT 시각 클레임은 초 단위라 밀리초를 버린다.
		Instant now = this.clock.instant().truncatedTo(ChronoUnit.SECONDS);
		return JwtClaimsSet.builder().issuedAt(now).expiresAt(now.plus(ttl)).claim(CLAIM_TYPE, type);
	}

	private String encode(JwtClaimsSet.Builder claims) {
		JwsHeader header = JwsHeader.with(ALGORITHM).type("JWT").build();
		return this.encoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
	}

	private JwtDecoder decoder(SecretKey key, String type, OAuth2TokenValidator<Jwt> claimsValidator) {
		NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(ALGORITHM).build();
		// 발급과 검증을 같은 서버들이 하므로 시계 오차 허용을 두지 않는다. exp가 없는 토큰은 거부한다.
		JwtTimestampValidator timestamps = new JwtTimestampValidator(Duration.ZERO);
		timestamps.setAllowEmptyExpiryClaim(false);
		timestamps.setClock(this.clock);
		// setJwtValidator는 기본 검증기(JwtValidators.createDefault)를 대신하므로, 기본에 들어 있던
		// JOSE 헤더 typ 검증(JwtTypeValidator.jwt())을 직접 넣는다. 용도 구분은 헤더가 아니라 typ 클레임으로 한다.
		decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtTypeValidator.jwt(), timestamps,
				typeValidator(type), claimsValidator));
		return decoder;
	}

	private static OAuth2TokenValidator<Jwt> typeValidator(String expected) {
		return (jwt) -> expected.equals(jwt.getClaimAsString(CLAIM_TYPE)) ? OAuth2TokenValidatorResult.success()
				: failure("typ is not " + expected);
	}

	private static OAuth2TokenValidator<Jwt> accountClaimsValidator() {
		return (jwt) -> {
			List<OAuth2Error> errors = new ArrayList<>();
			if (!isUuid(jwt.getSubject())) {
				errors.add(error("sub is not a uuid"));
			}
			if (AccountRole.fromCode(jwt.getClaimAsString(CLAIM_ROLE)).isEmpty()) {
				errors.add(error("unknown role"));
			}
			return OAuth2TokenValidatorResult.failure(errors);
		};
	}

	private static OAuth2TokenValidator<Jwt> signupClaimsValidator() {
		return (jwt) -> (isBlank(jwt.getClaimAsString(CLAIM_PROVIDER))
				|| isBlank(jwt.getClaimAsString(CLAIM_PROVIDER_UID))) ? failure("provider claims missing")
						: OAuth2TokenValidatorResult.success();
	}

	private static OAuth2TokenValidatorResult failure(String description) {
		return OAuth2TokenValidatorResult.failure(error(description));
	}

	private static OAuth2Error error(String description) {
		return new OAuth2Error("invalid_token", description, null);
	}

	private static boolean isUuid(String value) {
		if (value == null) {
			return false;
		}
		try {
			UUID.fromString(value);
			return true;
		}
		catch (IllegalArgumentException ex) {
			return false;
		}
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

	/**
	 * 가입용 토큰에 담긴 OAuth 확인 결과.
	 * @param provider OAuth 제공자 코드
	 * @param providerUid 제공자가 준 고유 ID
	 */
	public record SignupClaims(String provider, String providerUid) {

		// providerUid는 제공자 쪽 식별자라 로그에 남기지 않는다.
		@Override
		public String toString() {
			return "SignupClaims[provider=" + this.provider + "]";
		}

	}

}
