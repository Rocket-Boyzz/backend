package com.naeilmarket.rocket.dashboard.service;

/**
 * 추이 단위(API 명세서 §10 {@code unit}, BR-010: 일·주만). 핵심 지표({@code core})에는 영향이 없고 {@code range.unit}에 그대로 돌려준다. 추이
 * ({@code trend}, ROC-135)가 이 값으로 칸을 나눈다.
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
