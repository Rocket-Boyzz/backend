package com.naeilmarket.rocket.naver;

/**
 * 검색광고 키워드 도구의 월간 검색 수 한 줄.
 *
 * @param relKeyword 네이버가 돌려준 키워드(공백이 빠지고 대문자일 수 있다)
 * @param monthlyPc 지난 30일 PC 검색 수. 정수({@link Long}), 적으면 문자열 {@code "< 10"}, 알 수 없는 모양이면 {@code null}
 * @param monthlyMobile 지난 30일 모바일 검색 수. 모양은 {@code monthlyPc}와 같다
 */
public record KeywordVolume(String relKeyword, Object monthlyPc, Object monthlyMobile) {

}
