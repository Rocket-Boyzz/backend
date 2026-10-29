package com.naeilmarket.rocket.common.security;

import java.util.UUID;

/**
 * 인증된 요청의 주체(principal). accessToken의 {@code sub}(계정 ID)와 {@code role}에서 만든다.
 * 컨트롤러는 {@code @AuthenticationPrincipal AuthenticatedAccount account}로 받는다.
 * URL의 ID가 아니라 이 값으로 소유 여부를 확인한다(ADR-009, API 명세서 §13).
 */
public record AuthenticatedAccount(UUID id, AccountRole role) {

}
