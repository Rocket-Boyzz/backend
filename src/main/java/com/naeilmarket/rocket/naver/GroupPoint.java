package com.naeilmarket.rocket.naver;

/**
 * 쇼핑인사이트 성별·연령별 주별 클릭 지수 하나. 네이버가 준 값 그대로다.
 *
 * @param period 주 시작일 {@code YYYY-MM-DD}
 * @param group 성별 {@code f}·{@code m}, 또는 연령 {@code 10}·{@code 20}·…·{@code 60}(네이버 6구간, 60은 60대 이상)
 * @param ratio 0 이상의 숫자
 */
public record GroupPoint(String period, String group, Number ratio) {

}
