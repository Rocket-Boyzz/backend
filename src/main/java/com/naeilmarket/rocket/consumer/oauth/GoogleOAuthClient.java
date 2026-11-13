package com.naeilmarket.rocket.consumer.oauth;

import java.util.Map;

import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import com.naeilmarket.rocket.consumer.entity.OAuthProvider;

/**
 * Google OAuth 2.0(OpenID Connect). 출처(2026-10-29 확인):
 * https://developers.google.com/identity/protocols/oauth2/web-server (Step 5),
 * https://accounts.google.com/.well-known/openid-configuration
 *
 * <ul>
 * <li>토큰 교환: {@code POST https://oauth2.googleapis.com/token}, {@code client_id}, {@code client_secret},
 * {@code code}, {@code grant_type=authorization_code}, {@code redirect_uri}(콘솔에 등록한 값 중 인가 요청에 쓴 값).</li>
 * <li>인가 코드 거부: {@code invalid_grant}(Step 5 Errors, 잘못된 형식·만료) → fields code.
 * {@code redirect_uri_mismatch}는 문서상 인가 요청 단계(Step 3 Errors)의 오류이고 토큰 교환 오류로는 적혀 있지 않다. 그래도
 * 토큰 교환에서 오면 원인이 프론트가 보낸 redirectUri라 fields redirectUri로 본다(허용 목록에 있지만 인가 요청과 다른 값).
 * 나머지는 서버 설정·제공자 문제로 본다.</li>
 * <li>사용자 정보: discovery 문서의 {@code userinfo_endpoint}
 * {@code https://openidconnect.googleapis.com/v1/userinfo}, {@code Authorization: Bearer}, 고유 ID {@code sub}.
 * 프론트는 인가 요청 scope를 {@code openid}만 써서 이메일·이름을 받지 않는다. 받아도 읽지 않는다.</li>
 * </ul>
 */
class GoogleOAuthClient extends AbstractOAuthProviderClient {

	private static final Map<String, String> REJECTED_INPUT_ERRORS = Map.of("invalid_grant",
			InvalidAuthorizationCodeException.FIELD_CODE, "redirect_uri_mismatch",
			InvalidAuthorizationCodeException.FIELD_REDIRECT_URI);

	GoogleOAuthClient(OAuthProperties.Provider settings, RestClient restClient) {
		super(OAuthProvider.GOOGLE, settings, restClient);
	}

	@Override
	MultiValueMap<String, String> tokenRequestParameters(AuthorizationCodeRequest request) {
		MultiValueMap<String, String> parameters = new LinkedMultiValueMap<>();
		parameters.add("code", request.code());
		parameters.add("client_id", settings().clientId());
		parameters.add("client_secret", settings().clientSecret());
		parameters.add("redirect_uri", request.redirectUri());
		parameters.add("grant_type", "authorization_code");
		return parameters;
	}

	@Override
	Map<String, String> rejectedInputErrors() {
		return REJECTED_INPUT_ERRORS;
	}

	@Override
	Object extractUid(Map<String, Object> userInfo) {
		return userInfo.get("sub");
	}

}
