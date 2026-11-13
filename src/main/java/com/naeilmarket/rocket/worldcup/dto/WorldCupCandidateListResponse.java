package com.naeilmarket.rocket.worldcup.dto;

import java.util.List;

/**
 * 월드컵 후보 상품 목록 응답. 마지막 페이지이면 {@code nextCursor}는 {@code null}이다.
 */
public record WorldCupCandidateListResponse(List<WorldCupCandidateItem> items, String nextCursor) {

}
