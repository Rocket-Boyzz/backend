package com.naeilmarket.rocket.auth.dto;

public record AccessTokenResponse(String accessToken, String tokenType) {

	// 응답 객체가 로그에 찍혀도(Spring Web DEBUG·TRACE의 응답 본문) 토큰 원문이 남지 않게 한다(ROC-106).
	@Override
	public String toString() {
		return "AccessTokenResponse[accessToken=***, tokenType=" + this.tokenType + "]";
	}

}
