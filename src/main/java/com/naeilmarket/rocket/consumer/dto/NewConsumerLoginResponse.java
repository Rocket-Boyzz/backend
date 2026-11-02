package com.naeilmarket.rocket.consumer.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 처음 온 소비자. 계정이 아직 없어 accessToken·consumer·쿠키가 없다.
 */
public record NewConsumerLoginResponse(String signupToken, @JsonProperty("isNew") boolean isNew,
		boolean profileComplete) implements OAuthLoginResponse {

	// 응답 객체가 로그에 찍혀도(Spring Web DEBUG·TRACE의 응답 본문) 토큰 원문이 남지 않게 한다(ROC-106).
	@Override
	public String toString() {
		return "NewConsumerLoginResponse[signupToken=***, isNew=" + this.isNew + ", profileComplete="
				+ this.profileComplete + "]";
	}

}
