package com.naeilmarket.rocket.productdraft.dto;

/**
 * 반려 요청(API 명세서 §7). 사유 검사(필수·500자)는 오류 코드가 정해져 있어 서비스에서 한다.
 */
public record RejectRequest(String reason) {
}
