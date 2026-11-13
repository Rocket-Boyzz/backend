package com.naeilmarket.rocket.operator.dto;

/**
 * 로그인 응답. 기업 응답의 {@code company} 대신 {@code operator}를 준다. refreshToken은 본문에 넣지 않는다.
 */
public record OperatorLoginResponse(String accessToken, String tokenType, OperatorSummary operator) {

	// 응답 객체가 로그에 찍혀도(Spring Web DEBUG·TRACE의 응답 본문) 토큰 원문이 남지 않게 한다(ROC-106).
	@Override
	public String toString() {
		return "OperatorLoginResponse[accessToken=***, tokenType=" + this.tokenType + ", operator=" + this.operator
				+ "]";
	}

}
