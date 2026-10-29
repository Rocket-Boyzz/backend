package com.naeilmarket.rocket.consumer.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 기존 소비자. refreshToken은 본문이 아니라 쿠키로 준다.
 */
public record ExistingConsumerLoginResponse(String accessToken, String tokenType, ConsumerSummary consumer,
		@JsonProperty("isNew") boolean isNew, boolean profileComplete) implements OAuthLoginResponse {

}
