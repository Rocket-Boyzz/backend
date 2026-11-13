package com.naeilmarket.rocket.dashboard.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;

/**
 * 추이 단위(API 명세서 §10 {@code unit}, BR-010: 일·주만). 핵심 지표({@code core})에는 영향이 없고 {@code range.unit}에 그대로 돌려준다. 추이
 * ({@code trend}, ROC-135)가 이 값으로 칸을 나눈다. 주는 월요일에 시작한다(ADR-010·016).
 *
 * <p>
 * {@link #value()}는 PostgreSQL {@code date_trunc}의 단위 이름({@code day}·{@code week})과 같아 집계 SQL에 그대로 넘긴다. PostgreSQL의
 * {@code week}도 ISO 주(월요일 시작)라 {@link #periodStart}와 같은 칸을 만든다.
 */
public enum MetricsUnit {

	DAY("day"), WEEK("week");

	private final String value;

	MetricsUnit(String value) {
		this.value = value;
	}

	/** 요청·응답에 쓰는 소문자 값. */
	public String value() {
		return this.value;
	}

	/** 그 날짜(KST)가 속한 칸의 이름({@code period}). 일 단위는 그 날짜, 주 단위는 그 주 월요일. */
	public LocalDate periodStart(LocalDate date) {
		return (this == WEEK) ? date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) : date;
	}

	/** 다음 칸의 시작. */
	LocalDate nextPeriodStart(LocalDate periodStart) {
		return (this == WEEK) ? periodStart.plusWeeks(1) : periodStart.plusDays(1);
	}

	/**
	 * 소문자 {@code day}·{@code week}만 받는다(대소문자를 고치지 않는다).
	 * @return 맞는 단위. 없으면 {@code null}
	 */
	static MetricsUnit fromValue(String value) {
		for (MetricsUnit unit : values()) {
			if (unit.value.equals(value)) {
				return unit;
			}
		}
		return null;
	}

}
