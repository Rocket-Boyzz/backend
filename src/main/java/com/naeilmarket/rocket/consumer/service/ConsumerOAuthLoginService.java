package com.naeilmarket.rocket.consumer.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Service;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.consumer.entity.Consumer;
import com.naeilmarket.rocket.consumer.entity.OAuthProvider;
import com.naeilmarket.rocket.consumer.oauth.InvalidAuthorizationCodeException;
import com.naeilmarket.rocket.consumer.oauth.OAuthProviderClient;
import com.naeilmarket.rocket.consumer.oauth.OAuthProviderClient.AuthorizationCodeRequest;
import com.naeilmarket.rocket.consumer.oauth.OAuthProviderClients;
import com.naeilmarket.rocket.consumer.oauth.OAuthProviderException;
import com.naeilmarket.rocket.consumer.persistence.ConsumerRepository;

/**
 * 소비자 소셜 로그인(API 명세서 §4 POST /consumers/oauth/{provider}, ADR 2026-10-29-oauth-social-login).
 *
 * <ul>
 * <li>프론트가 받은 인가 코드를 제공자 토큰으로 바꾸고 고유 ID만 조회한다. 제공자 호출은 DB 트랜잭션 밖에서 한다.</li>
 * <li>같은 provider + providerUid가 있으면 그 계정으로 로그인한다. 다른 제공자는 별도 계정이다(이메일을 받지 않아 같은
 * 사람인지 알 수 없다).</li>
 * <li>처음 온 소비자는 계정을 만들지 않고 가입용 토큰만 준다. 계정은 프로필 입력 때 만든다
 * (ADR 2026-10-29-consumer-signup-flow).</li>
 * </ul>
 */
@Service
public class ConsumerOAuthLoginService {

	private static final Logger logger = LoggerFactory.getLogger(ConsumerOAuthLoginService.class);

	private final OAuthProviderClients clients;

	private final ConsumerRepository consumers;

	private final JwtTokenService tokens;

	public ConsumerOAuthLoginService(OAuthProviderClients clients, ConsumerRepository consumers,
			JwtTokenService tokens) {
		this.clients = clients;
		this.consumers = consumers;
		this.tokens = tokens;
	}

	/**
	 * 소셜 로그인 결과.
	 * @param provider 경로의 제공자 코드
	 * @param code 제공자가 준 인가 코드
	 * @param redirectUri 인가 요청에 쓴 redirectUri. 허용 목록에 있어야 한다
	 * @param state 인가 요청에 쓴 state. 네이버만 토큰 요청에 필요하다. 값이 맞는지는 프론트가 확인한다
	 * @throws BusinessException 지원하지 않거나 설정되지 않은 제공자면 {@code UNSUPPORTED_PROVIDER}, 입력이 비었거나 허용되지
	 * 않은 redirectUri·제공자가 거부한 인가 코드면 {@code INVALID_INPUT}, 탈퇴한 계정이면 {@code ACCOUNT_WITHDRAWN}, 제공자
	 * 장애면 {@code INTERNAL_ERROR}
	 */
	public OAuthLoginResult login(String provider, String code, String redirectUri, String state) {
		OAuthProvider oauthProvider = OAuthProvider.fromCode(provider)
			.orElseThrow(() -> new BusinessException(ErrorCode.UNSUPPORTED_PROVIDER));
		// 키가 없는 제공자는 이 서비스에서 쓰지 않는 제공자와 같다.
		OAuthProviderClient client = this.clients.configured(oauthProvider)
			.orElseThrow(() -> new BusinessException(ErrorCode.UNSUPPORTED_PROVIDER));
		validate(oauthProvider, code, redirectUri, state);

		String providerUid = fetchProviderUid(client, new AuthorizationCodeRequest(code, redirectUri, state));

		Optional<Consumer> found = this.consumers.findByIdentity(oauthProvider, providerUid);
		if (found.isEmpty()) {
			return new OAuthLoginResult.NewConsumer(this.tokens.issueSignupToken(oauthProvider.code(), providerUid));
		}
		Consumer consumer = found.get();
		if (consumer.isWithdrawn()) {
			throw new BusinessException(ErrorCode.ACCOUNT_WITHDRAWN);
		}
		this.consumers.updateLastLoginAt(consumer.getId(), Instant.now());
		return new OAuthLoginResult.ExistingConsumer(consumer);
	}

	private void validate(OAuthProvider provider, String code, String redirectUri, String state) {
		List<Map<String, String>> fields = new ArrayList<>();
		if (isBlank(code)) {
			fields.add(field("code", "인가 코드를 보내 주세요."));
		}
		if (isBlank(redirectUri)) {
			fields.add(field("redirectUri", "redirectUri를 보내 주세요."));
		}
		else if (!this.clients.isAllowedRedirectUri(redirectUri)) {
			fields.add(field("redirectUri", "허용되지 않은 redirectUri입니다."));
		}
		// 네이버 토큰 발급 요청은 state가 필수다(네이버 로그인 API 명세 3.2).
		if (provider == OAuthProvider.NAVER && isBlank(state)) {
			fields.add(field("state", "state를 보내 주세요."));
		}
		if (!fields.isEmpty()) {
			throw invalidInput(fields);
		}
	}

	private String fetchProviderUid(OAuthProviderClient client, AuthorizationCodeRequest request) {
		try {
			return client.fetchProviderUid(request);
		}
		catch (InvalidAuthorizationCodeException ex) {
			// 메시지에는 걸러 낸 제공자 오류 코드만 있다. 키 설정 오류일 수도 있는 코드(네이버 unauthorized_client)는 WARN.
			if (ex.isPossibleMisconfiguration()) {
				logger.warn("OAuth authorization request rejected (check client credentials): {}", ex.getMessage());
			}
			else {
				logger.info("OAuth authorization request rejected: {}", ex.getMessage());
			}
			throw invalidInput(List.of(rejectedField(ex.getField())));
		}
		catch (OAuthProviderException ex) {
			// 공통 오류 코드에 외부 호출 실패(502) 코드가 없어 500 INTERNAL_ERROR로 응답한다(ADR 2026-10-29-oauth-social-login).
			logger.warn("OAuth provider call failed: {}", ex.getMessage());
			throw new BusinessException(ErrorCode.INTERNAL_ERROR);
		}
	}

	private static Map<String, String> rejectedField(String name) {
		if (InvalidAuthorizationCodeException.FIELD_REDIRECT_URI.equals(name)) {
			return field(name, "redirectUri가 인가 요청에 쓴 값과 다릅니다. 소셜 로그인을 다시 진행해 주세요.");
		}
		return field(InvalidAuthorizationCodeException.FIELD_CODE,
				"인가 코드가 유효하지 않습니다. 소셜 로그인을 다시 진행해 주세요.");
	}

	private static Map<String, String> field(String name, String reason) {
		return Map.of("field", name, "reason", reason);
	}

	private static BusinessException invalidInput(List<Map<String, String>> fields) {
		return new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
				Map.of("fields", fields));
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

	/**
	 * 소셜 로그인 결과. 기존 소비자면 계정, 처음 온 소비자면 가입용 토큰이다.
	 */
	public sealed interface OAuthLoginResult {

		record ExistingConsumer(Consumer consumer) implements OAuthLoginResult {

		}

		record NewConsumer(String signupToken) implements OAuthLoginResult {

			// 가입용 토큰 원문이 로그에 남지 않게 한다.
			@Override
			public String toString() {
				return "NewConsumer[***]";
			}

		}

	}

}
