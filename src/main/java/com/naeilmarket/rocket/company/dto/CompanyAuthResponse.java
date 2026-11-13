package com.naeilmarket.rocket.company.dto;

/**
 * 가입(201)·로그인(200) 응답. refreshToken은 본문에 넣지 않는다.
 */
public record CompanyAuthResponse(String accessToken, String tokenType, CompanySummary company) {

	// 응답 객체가 로그에 찍혀도(Spring Web DEBUG·TRACE의 응답 본문) 토큰 원문이 남지 않게 한다(ROC-106).
	@Override
	public String toString() {
		return "CompanyAuthResponse[accessToken=***, tokenType=" + this.tokenType + ", company=" + this.company + "]";
	}

}
