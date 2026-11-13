package com.naeilmarket.rocket.dashboard.service;

/**
 * 서버 판정의 표시 톤(공통 ADR-040 제안의 공통 판정 형식 {@code judgement.tone}, frontend {@code JudgementTone}, Figma Judgement Pill).
 * 화면은 이 값으로 판정 표시의 색을 고른다. 응답에는 {@link #value()}(소문자)를 쓴다.
 *
 * <p>
 * {@link #NEGATIVE}는 frontend 형식에 있어 두지만 ROC-138 판정(표본·추이·핵심 타깃)은 쓰지 않는다. 하락도 {@link #CAUTION}이다.
 */
public enum JudgementTone {

	POSITIVE("positive"), NEUTRAL("neutral"), CAUTION("caution"), NEGATIVE("negative");

	private final String value;

	JudgementTone(String value) {
		this.value = value;
	}

	public String value() {
		return this.value;
	}

}
