package com.naeilmarket.rocket.consumer.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 기존 소비자. refreshToken은 본문이 아니라 쿠키로 준다.
 */
public record ExistingConsumerLoginResponse(String accessToken, String tokenType, ConsumerSummary consumer,
		@JsonProperty("isNew") boolean isNew, boolean profileComplete) implements OAuthLoginResponse {

	// 응답 객체가 로그에 찍혀도(Spring Web DEBUG·TRACE의 응답 본문) 토큰 원문이 남지 않게 한다(ROC-106).
	@Override
	public String toString() {
		return "ExistingConsumerLoginResponse[accessToken=***, tokenType=" + this.tokenType + ", consumer="
				+ this.consumer + ", isNew=" + this.isNew + ", profileComplete=" + this.profileComplete + "]";
	}

}
