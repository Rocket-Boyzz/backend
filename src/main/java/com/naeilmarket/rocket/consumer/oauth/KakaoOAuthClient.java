package com.naeilmarket.rocket.consumer.oauth;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import com.naeilmarket.rocket.consumer.entity.OAuthProvider;

/**
 * 카카오 로그인 REST API. 출처(2026-10-29 확인): https://developers.kakao.com/docs/ko/kakaologin/rest-api,
 * 오류 코드 https://developers.kakao.com/docs/ko/kakaologin/trouble-shooting
 *
 * <ul>
 * <li>토큰 받기: {@code POST https://kauth.kakao.com/oauth/token}, {@code application/x-www-form-urlencoded;charset=utf-8},
 * {@code grant_type=authorization_code}, {@code client_id}(REST API 키), {@code redirect_uri}(인가 코드 요청과 같은 값),
 * {@code code}, {@code client_secret}(앱에서 Client Secret을 켜면 필수라 항상 보낸다).</li>
 * <li>토큰 요청 오류(트러블슈팅 문서의 토큰 요청 표): KOE320(코드 재사용·만료·없음)·KOE303(인가 요청과 redirect_uri가 다름)
 * 모두 {@code invalid_grant}라 인가 코드 거부(fields code)로 본다. KOE010·KOE101·KOE114 등 {@code invalid_client},
 * KOE009 {@code misconfigured}, KOE237(요청 한도 초과) {@code invalid_request}는 서버 설정·제공자 문제다.
 * 등록되지 않은 redirect_uri(KOE006)는 인가 코드 요청 단계 오류라 토큰 요청까지 오지 않는다.</li>
 * <li>사용자 정보 가져오기: {@code GET https://kapi.kakao.com/v2/user/me}, {@code Authorization: Bearer},
 * 회원번호 {@code id}(Long). 다른 필드는 읽지 않는다.</li>
 * </ul>
 */
class KakaoOAuthClient extends AbstractOAuthProviderClient {

	private static final Map<String, String> REJECTED_INPUT_ERRORS = Map.of("invalid_grant",
			InvalidAuthorizationCodeException.FIELD_CODE);

	KakaoOAuthClient(OAuthProperties.Provider settings, RestClient restClient) {
		super(OAuthProvider.KAKAO, settings, restClient);
	}

	@Override
	MultiValueMap<String, String> tokenRequestParameters(AuthorizationCodeRequest request) {
		MultiValueMap<String, String> parameters = new LinkedMultiValueMap<>();
		parameters.add("grant_type", "authorization_code");
		parameters.add("client_id", settings().clientId());
		parameters.add("redirect_uri", request.redirectUri());
		parameters.add("code", request.code());
		parameters.add("client_secret", settings().clientSecret());
		return parameters;
	}

	@Override
	Map<String, String> rejectedInputErrors() {
		return REJECTED_INPUT_ERRORS;
	}

	@Override
	Object extractUid(Map<String, Object> userInfo) {
		return userInfo.get("id");
	}

	// 문서의 요청 헤더 표가 Content-Type을 필수로 적어 본문이 없는 GET에도 보낸다.
	@Override
	void addUserInfoHeaders(HttpHeaders headers) {
		headers.setContentType(new MediaType(MediaType.APPLICATION_FORM_URLENCODED, StandardCharsets.UTF_8));
	}

}
