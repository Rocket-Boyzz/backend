package com.naeilmarket.rocket.bdd;

import java.time.LocalDate;

import io.cucumber.java.ParameterType;

/**
 * 여러 영역의 문장이 함께 쓰는 매개변수 형식.
 */
public class ParameterTypes {

	/**
	 * "3,000"처럼 천 단위 쉼표가 있는 원 단위 금액. 세 자리 이하("300")는 쉼표 없이도 받는다. 네 자리 이상은 쉼표가 있어야
	 * 한다. {@code {int}}는 쉼표에서 끊긴다.
	 */
	@ParameterType("\\d{1,3}(?:,\\d{3})*")
	public int amount(String value) {
		return Integer.parseInt(value.replace(",", ""));
	}

	/**
	 * "2026-10-26"처럼 쓴 날짜(YYYY-MM-DD). 대시보드 지표의 날짜는 Asia/Seoul 기준이라 시간대 없는 날짜로 받는다.
	 */
	@ParameterType("\\d{4}-\\d{2}-\\d{2}")
	public LocalDate date(String value) {
		return LocalDate.parse(value);
	}

}
