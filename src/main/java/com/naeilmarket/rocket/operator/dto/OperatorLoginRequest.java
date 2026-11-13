package com.naeilmarket.rocket.operator.dto;

public record OperatorLoginRequest(String loginId, String password) {

	// 요청 객체가 로그에 찍혀도 비밀번호 원문이 남지 않게 한다(API 명세서 §13).
	@Override
	public String toString() {
		return "OperatorLoginRequest[loginId=" + this.loginId + "]";
	}

}
