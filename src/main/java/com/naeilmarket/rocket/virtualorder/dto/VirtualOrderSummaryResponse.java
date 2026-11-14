package com.naeilmarket.rocket.virtualorder.dto;

/**
 * 소비자 본인 가상 주문 누적 합계(마이페이지 "지킨 돈", 공통 ADR-077 제안, ROC-338). 기간 구분 없이 본인 주문 전체를 합한다. 취소 개념이
 * 없어 모든 주문을 넣는다. 주문이 없으면 둘 다 0이다.
 * @param totalAmount 주문 합계({@code virtualOrder.totalAmount})의 합(원, 정수, 0 이상)
 * @param orderCount 주문 수({@code virtualOrder} 행 수, 품목 수가 아니다)
 */
public record VirtualOrderSummaryResponse(long totalAmount, long orderCount) {
}
