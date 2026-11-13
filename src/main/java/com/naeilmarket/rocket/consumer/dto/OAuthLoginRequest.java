package com.naeilmarket.rocket.consumer.dto;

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
