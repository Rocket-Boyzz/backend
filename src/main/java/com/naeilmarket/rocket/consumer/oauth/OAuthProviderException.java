package com.naeilmarket.rocket.consumer.oauth;

import com.naeilmarket.rocket.consumer.entity.OAuthProvider;

/**
 * 제공자 호출이 사용자가 고칠 수 없는 이유로 실패했다(네트워크·제한 시간 초과·5xx·응답 형식 이상·클라이언트 인증 실패).
 *
 * <p>메시지는 그대로 로그에 남기므로 제공자·단계·HTTP 상태·제공자 오류 코드·예외 클래스 이름만 넣는다. 제공자 응답 원문,
 * 토큰, 인가 코드, 클라이언트 시크릿은 넣지 않는다. 같은 이유로 원인 예외도 붙이지 않는다(RestClient 예외 메시지에 응답
 * 본문이 들어간다).
 */
public class OAuthProviderException extends RuntimeException {

	public OAuthProviderException(OAuthProvider provider, String step, String reason) {
		super(provider.code() + " " + step + " failed: " + reason);
	}

}
