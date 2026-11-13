package com.naeilmarket.rocket.ideaanalysis.dto;

/**
 * 1차 아이디어 분석 요청(API 명세서 §6 {@code POST /idea-analyses}). 검증 전이라 비어 있을 수 있다.
 *
 * @param oneLiner 기업이 쓴 상품 한 줄 소개. 앞뒤 공백을 지운 뒤 1~200자
 */
public record IdeaAnalysisRequest(String oneLiner) {

	public static final IdeaAnalysisRequest EMPTY = new IdeaAnalysisRequest(null);

	// 기업이 쓴 소개가 로그에 남지 않게 한다.
	@Override
	public String toString() {
		return "IdeaAnalysisRequest[oneLiner=" + ((this.oneLiner != null) ? "(" + this.oneLiner.length() + " chars)" : null)
				+ "]";
	}

}
