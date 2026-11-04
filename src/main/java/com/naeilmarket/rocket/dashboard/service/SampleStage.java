package com.naeilmarket.rocket.dashboard.service;

/**
 * 표본 충분도 단계(공통 ADR-029 제안). 상품 전체의 고유 조회자로 정한다({@link SampleStageRule}). 응답 {@code proposed.sample.judgement}의
 * {@code code}·{@code tone}이다. 화면 문구({@code label})는 {@link JudgementLabels}(임시)에 있다.
 */
public enum SampleStage {

	/** 소표본 기준(30명) 미만. */
	INSUFFICIENT("insufficient", JudgementTone.CAUTION),

	/** 소표본 기준 이상, 판정 가능 기준(100명) 미만. */
	PRELIMINARY("preliminary", JudgementTone.NEUTRAL),

	/** 판정 가능 기준(100명) 이상. */
	JUDGEABLE("judgeable", JudgementTone.POSITIVE);

	private final String code;

	private final JudgementTone tone;

	SampleStage(String code, JudgementTone tone) {
		this.code = code;
		this.tone = tone;
	}

	public String code() {
		return this.code;
	}

	public JudgementTone tone() {
		return this.tone;
	}

}
