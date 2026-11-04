package com.naeilmarket.rocket.naver;

/**
 * 쇼핑인사이트 주별 클릭 지수 하나. 네이버가 준 값 그대로다(같은 요청 안에서만 비교할 수 있는 상대값).
 *
 * @param period 주 시작일 {@code YYYY-MM-DD}
 * @param ratio 0 이상의 숫자(정수 또는 소수, 네이버 응답 그대로)
 */
public record TrendPoint(String period, Number ratio) {

}
