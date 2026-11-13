package com.naeilmarket.rocket.worldcup.dto;

import java.util.List;

/**
 * 소비자 월드컵 목록 응답. 마지막 페이지이면 {@code nextCursor}는 {@code null}이다.
 */
public record ConsumerWorldCupListResponse(List<ConsumerWorldCupListItem> items, String nextCursor) {

}
