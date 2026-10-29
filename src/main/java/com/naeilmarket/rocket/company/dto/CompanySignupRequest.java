package com.naeilmarket.rocket.company.dto;

public record CompanySignupRequest(String name, String bizRegNo, String loginId, String password,
		String passwordConfirm) {

	// 요청 객체가 로그에 찍혀도 비밀번호·사업자등록번호 원문이 남지 않게 한다(API 명세서 §13).
	@Override
	public String toString() {
		return "CompanySignupRequest[name=" + this.name + ", loginId=" + this.loginId + "]";
	}

}
