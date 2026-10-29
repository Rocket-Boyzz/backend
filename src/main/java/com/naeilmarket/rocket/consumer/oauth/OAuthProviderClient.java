package com.naeilmarket.rocket.consumer.oauth;

import com.naeilmarket.rocket.consumer.entity.OAuthProvider;

/**
 * 소셜 로그인 제공자 하나와의 통신. 인가 코드를 제공자 토큰으로 바꾼 뒤 사용자 정보 API에서 고유 ID만 꺼낸다
 * (ADR 2026-10-29-oauth-social-login).
 *
 * <p>이메일·이름·별명 같은 다른 값은 응답에 있어도 읽지 않는다(ADR-018, NFR-007). 제공자 토큰은 이 호출 안에서만 쓰고
 * 저장하지 않는다.
 */
public interface OAuthProviderClient {

	OAuthProvider provider();

	/**
	 * 인가 코드로 제공자 사용자의 고유 ID를 조회한다.
	 * @param request 프론트가 받은 인가 코드와 그때 쓴 redirectUri·state
	 * @return 제공자가 준 고유 ID(카카오 {@code id}, 네이버 {@code response.id}, Google {@code sub})
	 * @throws InvalidAuthorizationCodeException 제공자가 인가 코드를 거부했을 때(잘못됐거나 만료·이미 사용)
	 * @throws OAuthProviderException 제공자 장애·응답 형식 이상·설정 오류 등 사용자가 고칠 수 없는 실패
	 */
	String fetchProviderUid(AuthorizationCodeRequest request);

	/**
	 * @param code 제공자가 프론트 redirectUri로 돌려준 인가 코드
	 * @param redirectUri 인가 요청에 쓴 redirectUri(허용 목록 확인을 마친 값)
	 * @param state 인가 요청에 쓴 state. 네이버 토큰 요청에만 보낸다
	 */
	record AuthorizationCodeRequest(String code, String redirectUri, String state) {

		// 인가 코드는 한 번만 쓸 수 있지만 유효 시간 안에는 토큰으로 바꿀 수 있어 로그에 남기지 않는다.
		@Override
		public String toString() {
			return "AuthorizationCodeRequest[redirectUri=" + this.redirectUri + "]";
		}

	}

}
