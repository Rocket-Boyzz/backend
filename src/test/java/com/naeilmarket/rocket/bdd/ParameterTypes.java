package com.naeilmarket.rocket.bdd;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;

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

	/**
	 * 오프셋이 있는 ISO 8601 시각. "2026-11-01T14:59:59Z"(UTC)와 "2026-10-27T10:00:00+09:00"(KST)을 모두 받는다. 이벤트 발생 시각
	 * ({@code occurredAt})을 문장에 그대로 쓸 때 받는다. 오프셋이 없는 시각은 시간대를 알 수 없어 받지 않는다.
	 */
	@ParameterType("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?(?:Z|[+-]\\d{2}:\\d{2})")
	public Instant instant(String value) {
		return OffsetDateTime.parse(value).toInstant();
	}

	/**
	 * "0.123"·"0.75"·"1"처럼 쓴 0~1 비율(전환율). 응답 숫자의 원문(끝의 0까지)과 비교하려고 숫자로 바꾸지 않고 문자열 그대로 받는다.
	 */
	@ParameterType("\\d+(?:\\.\\d+)?")
	public String rate(String value) {
		return value;
	}

}
