package com.naeilmarket.rocket.company.dto;

/**
 * 가입(201)·로그인(200) 응답. refreshToken은 본문에 넣지 않는다.
 */
public record CompanyAuthResponse(String accessToken, String tokenType, CompanySummary company) {

}
