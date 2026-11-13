package com.naeilmarket.rocket.company.dto;

/**
 * 기업 가입 1단계 사업자등록번호 확인 요청(API 명세서 §4 {@code POST /companies/bizno-check}).
 */
public record BizNoCheckRequest(String name, String bizRegNo) {

	// 요청 로그·예외 메시지에 사업자등록번호 원문이 남지 않게 한다(§13).
	@Override
	public String toString() {
		return "BizNoCheckRequest[name=" + this.name + ", bizRegNo=***]";
	}

}
