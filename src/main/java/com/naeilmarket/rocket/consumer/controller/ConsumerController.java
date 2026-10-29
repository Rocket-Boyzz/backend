package com.naeilmarket.rocket.consumer.controller;

import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.AuthTokenIssuer;
import com.naeilmarket.rocket.common.security.AuthTokenIssuer.IssuedTokens;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.JwtTokenService.SignupClaims;
import com.naeilmarket.rocket.consumer.entity.Consumer;
import com.naeilmarket.rocket.consumer.service.ConsumerAccountService;
import com.naeilmarket.rocket.consumer.service.ConsumerOAuthLoginService;
import com.naeilmarket.rocket.consumer.service.ConsumerOAuthLoginService.OAuthLoginResult;

/**
 * 소비자 계정 API(API 명세서 §4, ADR 2026-10-29-oauth-social-login).
 *
 * <ol>
 * <li>{@code POST /consumers/oauth/{provider}}(비회원): 인가 코드로 로그인. 기존 소비자는 accessToken + refreshToken 쿠키,
 * 처음 온 소비자는 가입용 토큰(signupToken)만 받는다.</li>
 * <li>{@code PUT /consumers/me/profile}({@code Authorization: Bearer {signupToken}}): 닉네임·연령대·성별로 가입을 마치고
 * 로그인 상태가 된다(accessToken + refreshToken 쿠키).</li>
 * <li>{@code GET /consumers/me}(소비자 accessToken): 내 계정.</li>
 * </ol>
 */
@RestController
@RequestMapping("/api/v1/consumers")
public class ConsumerController {

	private final ConsumerOAuthLoginService loginService;

	private final ConsumerAccountService accountService;

	private final AuthTokenIssuer tokenIssuer;

	public ConsumerController(ConsumerOAuthLoginService loginService, ConsumerAccountService accountService,
			AuthTokenIssuer tokenIssuer) {
		this.loginService = loginService;
		this.accountService = accountService;
		this.tokenIssuer = tokenIssuer;
	}

	/**
	 * 본문이 없어도 받아서 제공자 확인(UNSUPPORTED_PROVIDER)을 입력 확인보다 먼저 한다.
	 */
	@PostMapping("/oauth/{provider}")
	public ResponseEntity<OAuthLoginResponse> login(@PathVariable String provider,
			@RequestBody(required = false) OAuthLoginRequest request) {
		OAuthLoginRequest body = (request != null) ? request : new OAuthLoginRequest(null, null, null);
		OAuthLoginResult result = this.loginService.login(provider, body.code(), body.redirectUri(), body.state());
		return switch (result) {
			case OAuthLoginResult.NewConsumer newConsumer ->
				ResponseEntity.ok(new NewConsumerLoginResponse(newConsumer.signupToken(), true, false));
			case OAuthLoginResult.ExistingConsumer existing -> {
				Consumer consumer = existing.consumer();
				IssuedTokens tokens = this.tokenIssuer.issue(consumer.getId(), AccountRole.CONSUMER);
				yield ResponseEntity.ok()
					.header(HttpHeaders.SET_COOKIE, tokens.refreshCookie().toString())
					.body(new ExistingConsumerLoginResponse(tokens.accessToken(), AuthTokenIssuer.TOKEN_TYPE,
							ConsumerSummary.from(consumer), false, true));
			}
		};
	}

	/**
	 * 가입 완료. 보안 설정이 이 경로에서만 가입용 토큰을 인증 수단으로 받는다(주체 {@link SignupClaims}).
	 * 이미 가입한 소비자의 accessToken(주체 {@link AuthenticatedAccount})이면 409 {@code CONFLICT}다.
	 * 기업·운영자 토큰은 역할 규칙에서 403이다.
	 */
	@PutMapping("/me/profile")
	public ResponseEntity<SignupCompleteResponse> completeSignup(@AuthenticationPrincipal Object principal,
			@RequestBody(required = false) ProfileRequest request) {
		if (principal instanceof AuthenticatedAccount) {
			throw this.accountService.alreadySignedUp();
		}
		if (!(principal instanceof SignupClaims signup)) {
			throw new BusinessException(ErrorCode.UNAUTHORIZED);
		}
		ProfileRequest body = (request != null) ? request : new ProfileRequest(null, null, null);
		Consumer consumer = this.accountService.completeSignup(signup, body.nickname(), body.ageGroup(),
				body.gender());
		IssuedTokens tokens = this.tokenIssuer.issue(consumer.getId(), AccountRole.CONSUMER);
		return ResponseEntity.ok()
			.header(HttpHeaders.SET_COOKIE, tokens.refreshCookie().toString())
			.body(SignupCompleteResponse.from(consumer, tokens.accessToken()));
	}

	@GetMapping("/me")
	public ConsumerProfileResponse me(@AuthenticationPrincipal AuthenticatedAccount account) {
		return ConsumerProfileResponse.from(this.accountService.me(account));
	}

	/**
	 * @param code 제공자가 준 인가 코드
	 * @param redirectUri 인가 요청에 쓴 redirectUri
	 * @param state 인가 요청에 쓴 state. 네이버만 필요하다. 값 확인은 프론트가 한다
	 */
	public record OAuthLoginRequest(String code, String redirectUri, String state) {

		// 인가 코드는 유효 시간 안에 토큰으로 바꿀 수 있어 로그에 남기지 않는다.
		@Override
		public String toString() {
			return "OAuthLoginRequest[redirectUri=" + this.redirectUri + "]";
		}

	}

	public record ProfileRequest(String nickname, String ageGroup, String gender) {

	}

	/**
	 * 소셜 로그인 응답. 기존 소비자와 처음 온 소비자의 필드가 다르다.
	 */
	public sealed interface OAuthLoginResponse permits ExistingConsumerLoginResponse, NewConsumerLoginResponse {

	}

	/**
	 * 기존 소비자. refreshToken은 본문이 아니라 쿠키로 준다.
	 */
	public record ExistingConsumerLoginResponse(String accessToken, String tokenType, ConsumerSummary consumer,
			@JsonProperty("isNew") boolean isNew, boolean profileComplete) implements OAuthLoginResponse {

	}

	/**
	 * 처음 온 소비자. 계정이 아직 없어 accessToken·consumer·쿠키가 없다.
	 */
	public record NewConsumerLoginResponse(String signupToken, @JsonProperty("isNew") boolean isNew,
			boolean profileComplete) implements OAuthLoginResponse {

	}

	public record ConsumerSummary(UUID id, String nickname, String ageGroup, String gender) {

		static ConsumerSummary from(Consumer consumer) {
			return new ConsumerSummary(consumer.getId(), consumer.getNickname(), consumer.getAgeGroup().label(),
					consumer.getGender().label());
		}

	}

	/**
	 * 내 계정. 연령대·성별이 가입 때 필수라 계정이 있으면 profileComplete는 항상 true다.
	 */
	public record ConsumerProfileResponse(UUID id, String nickname, String ageGroup, String gender,
			boolean profileComplete) {

		static ConsumerProfileResponse from(Consumer consumer) {
			return new ConsumerProfileResponse(consumer.getId(), consumer.getNickname(),
					consumer.getAgeGroup().label(), consumer.getGender().label(), true);
		}

	}

	/**
	 * 가입 완료. 내 계정 응답에 로그인 토큰을 더했다. refreshToken은 쿠키로 준다.
	 */
	public record SignupCompleteResponse(UUID id, String nickname, String ageGroup, String gender,
			boolean profileComplete, String accessToken, String tokenType) {

		static SignupCompleteResponse from(Consumer consumer, String accessToken) {
			return new SignupCompleteResponse(consumer.getId(), consumer.getNickname(),
					consumer.getAgeGroup().label(), consumer.getGender().label(), true, accessToken,
					AuthTokenIssuer.TOKEN_TYPE);
		}

	}

}
