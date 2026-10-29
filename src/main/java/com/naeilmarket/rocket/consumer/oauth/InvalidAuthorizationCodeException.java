package com.naeilmarket.rocket.consumer.oauth;

import com.naeilmarket.rocket.consumer.OAuthProvider;

/**
 * 제공자가 인가 코드를 거부했다(잘못됐거나 만료·이미 사용됐거나 redirectUri가 인가 요청과 다름).
 * 사용자가 소셜 로그인을 다시 하면 해결되므로 400 {@code INVALID_INPUT}으로 응답한다.
 *
 * <p>메시지에는 제공자의 오류 코드(예: {@code invalid_grant})만 넣는다. 제공자의 오류 설명에는 인가 코드 원문이 들어갈 수
 * 있어(카카오 KOE320) 넣지 않는다.
 */
public class InvalidAuthorizationCodeException extends RuntimeException {

	public InvalidAuthorizationCodeException(OAuthProvider provider, String providerError) {
		super(provider.code() + " rejected the authorization code: " + providerError);
	}

}
