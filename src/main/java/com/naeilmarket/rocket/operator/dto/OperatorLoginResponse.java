package com.naeilmarket.rocket.operator.dto;

/**
 * 로그인 응답. 기업 응답의 {@code company} 대신 {@code operator}를 준다. refreshToken은 본문에 넣지 않는다.
 */
public record OperatorLoginResponse(String accessToken, String tokenType, OperatorSummary operator) {

}
