package com.naeilmarket.rocket.consumer.dto;

/**
 * 소셜 로그인 응답. 기존 소비자와 처음 온 소비자의 필드가 다르다.
 */
public sealed interface OAuthLoginResponse permits ExistingConsumerLoginResponse, NewConsumerLoginResponse {

}

