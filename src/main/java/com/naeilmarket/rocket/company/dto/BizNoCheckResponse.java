package com.naeilmarket.rocket.company.dto;

/**
 * 사업자등록번호 확인 결과. 가입할 수 없는 번호는 오류 응답으로 알리므로 성공 응답의 {@code available}은 언제나 true다.
 */
public record BizNoCheckResponse(boolean available, String maskedBizRegNo) {

}
