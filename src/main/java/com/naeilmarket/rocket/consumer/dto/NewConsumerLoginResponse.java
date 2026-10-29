package com.naeilmarket.rocket.consumer.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 처음 온 소비자. 계정이 아직 없어 accessToken·consumer·쿠키가 없다.
 */
public record NewConsumerLoginResponse(String signupToken, @JsonProperty("isNew") boolean isNew,
		boolean profileComplete) implements OAuthLoginResponse {

}
