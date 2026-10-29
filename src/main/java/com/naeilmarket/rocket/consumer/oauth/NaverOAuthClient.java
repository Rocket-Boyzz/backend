package com.naeilmarket.rocket.consumer.oauth;

import java.util.Map;
import java.util.Set;

import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import com.naeilmarket.rocket.consumer.entity.OAuthProvider;

/**
 * 네이버 로그인 API. 출처(2026-10-29 확인): https://developers.naver.com/docs/login/api/api.md,
 * https://developers.naver.com/docs/login/profile/profile.md
 *
 * <ul>
 * <li>접근 토큰 발급 요청: {@code https://nid.naver.com/oauth2.0/token}(GET·POST, POST로 보낸다),
 * {@code grant_type=authorization_code}, {@code client_id}, {@code client_secret}, {@code code},
 * {@code state}(발급 때 필수). 요청 변수 표에 {@code redirect_uri}가 없어 보내지 않는다.</li>
 * <li>오류는 응답의 {@code error}·{@code error_description} 필드로 온다. 문서의 오류 코드 가운데
 * {@code invalid_request}(파라미터·요청문이 잘못됨)와 {@code unauthorized_client}(인증받지 않은 인가 코드로 요청)는 인가
 * 코드·state가 잘못된 경우로 본다. 서버가 보내는 다른 변수는 고정값이라 사용자 입력 말고는 잘못될 것이 없다.
 * {@code invalid_grant}는 문서 목록에 없지만 OAuth 2.0 표준(RFC 6749 §5.2)의 인가 코드 거부 코드라 함께 둔다.
 * {@code server_error} 등 나머지는 제공자 장애다. {@code unauthorized_client}는 토큰 폐기 표에서 "client_id/client_secret
 * 인증 실패"로도 쓰여 키 설정 오류일 수 있으므로 WARN으로 남긴다.</li>
 * <li>회원 프로필 조회: {@code GET https://openapi.naver.com/v1/nid/me}, {@code Authorization: Bearer},
 * 결과 코드 {@code resultcode}("00"이 성공, 응답 예시 기준), 동일인 식별 정보 {@code response.id}(String,
 * 애플리케이션마다 다름). 이메일·이름·연령대 등 다른 필드는 읽지 않는다.</li>
 * </ul>
 */
class NaverOAuthClient extends AbstractOAuthProviderClient {

	private static final Map<String, String> REJECTED_INPUT_ERRORS = Map.of("invalid_request",
			InvalidAuthorizationCodeException.FIELD_CODE, "unauthorized_client",
			InvalidAuthorizationCodeException.FIELD_CODE, "invalid_grant", InvalidAuthorizationCodeException.FIELD_CODE);

	private static final Set<String> POSSIBLE_MISCONFIGURATION_ERRORS = Set.of("unauthorized_client");

	private static final String RESULT_SUCCESS = "00";

	NaverOAuthClient(OAuthProperties.Provider settings, RestClient restClient) {
		super(OAuthProvider.NAVER, settings, restClient);
	}

	@Override
	MultiValueMap<String, String> tokenRequestParameters(AuthorizationCodeRequest request) {
		MultiValueMap<String, String> parameters = new LinkedMultiValueMap<>();
		parameters.add("grant_type", "authorization_code");
		parameters.add("client_id", settings().clientId());
		parameters.add("client_secret", settings().clientSecret());
		parameters.add("code", request.code());
		parameters.add("state", request.state());
		return parameters;
	}

	@Override
	Map<String, String> rejectedInputErrors() {
		return REJECTED_INPUT_ERRORS;
	}

	@Override
	Set<String> possibleMisconfigurationErrors() {
		return POSSIBLE_MISCONFIGURATION_ERRORS;
	}

	@Override
	Object extractUid(Map<String, Object> userInfo) {
		if (!RESULT_SUCCESS.equals(userInfo.get("resultcode"))) {
			return null;
		}
		return (userInfo.get("response") instanceof Map<?, ?> response) ? response.get("id") : null;
	}

}
