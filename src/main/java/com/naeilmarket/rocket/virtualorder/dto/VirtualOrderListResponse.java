package com.naeilmarket.rocket.virtualorder.dto;

import java.util.List;

/**
 * 내 가상 주문 목록(API 명세서 §8). 항목은 {@code POST /virtual-orders} 성공 응답과 같은 모양이다. 다음 페이지가 없으면
 * {@code nextCursor}는 {@code null}.
 */
public record VirtualOrderListResponse(List<VirtualOrderResponse> items, String nextCursor) {
}
