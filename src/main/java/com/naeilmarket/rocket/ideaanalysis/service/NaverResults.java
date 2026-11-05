package com.naeilmarket.rocket.ideaanalysis.service;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import com.naeilmarket.rocket.naver.GroupPoint;
import com.naeilmarket.rocket.naver.TrendPoint;

/**
 * AI 서버 {@code POST /ai/v1/idea-analyses/{jobId}/naver-results}의 본문(ai#72 {@code app/trends/schemas.py} {@code NaverResults}).
 * backend가 네이버 쇼핑인사이트·검색광고 응답 원값으로 만든다. 값이 없는 {@code errorCode}·검색 수는 키를 뺀다.
 *
 * <p>
 * 형식 규칙(어기면 AI가 400 {@code INVALID_INPUT}): elements 그룹 정확히 1개(항목 1~5), compound 그룹 0~1개(항목 1~4, 성별·연령 없음),
 * 항목 {@code status}는 {@code ok}(주별 값 1개 이상)·{@code no_data}·{@code failed}, 검색 수 0~20개.
 *
 * @param period 조회 기간(주 단위)
 * @param groups elements 그룹 하나와 compound 그룹 0~1개
 * @param searchVolume 검색광고 월간 검색 수. 키가 없으면 빈 목록
 */
@JsonPropertyOrder({ "period", "groups", "searchVolume" })
record NaverResults(Period period, List<Group> groups, List<SearchVolume> searchVolume) {

	// 검색어가 로그에 남지 않게 한다.
	@Override
	public String toString() {
		return "NaverResults[groups=" + this.groups.size() + ", searchVolume=" + this.searchVolume.size() + "]";
	}

	@JsonPropertyOrder({ "startDate", "endDate", "timeUnit" })
	record Period(String startDate, String endDate, String timeUnit) {

	}

	/** 같은 쇼핑인사이트 요청으로 조회한 항목 묶음. 지수는 이 그룹 안에서만 비교할 수 있다. */
	sealed interface Group permits ElementsGroup, CompoundGroup {

	}

	/**
	 * 요소(재료·형태·상품 종류) 그룹. 식품 분야 한 요청이다.
	 * @param scope 늘 {@code elements}
	 * @param categoryName 늘 "식품"
	 */
	@JsonPropertyOrder({ "scope", "categoryName", "items" })
	record ElementsGroup(String scope, String categoryName, List<ElementItem> items) implements Group {

	}

	/**
	 * 합성어 그룹. 분류된 세부 카테고리 분야 한 요청이다.
	 * @param scope 늘 {@code compound}
	 * @param categoryName 세부 카테고리 이름
	 * @param productTerm 합성어를 만든 상품 종류(첫 product 요소, 없으면 세부 카테고리 이름)
	 */
	@JsonPropertyOrder({ "scope", "categoryName", "productTerm", "items" })
	record CompoundGroup(String scope, String categoryName, String productTerm,
			List<CompoundItem> items) implements Group {

	}

	/**
	 * 요소 항목. 성별·연령은 상품 종류가 아닌 요소의 추이가 {@code ok}일 때만 채운다.
	 * @param errorCode {@code failed}일 때만 {@code TIMEOUT}·{@code AUTH}·{@code RATE_LIMITED}·{@code HTTP_ERROR}
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	@JsonPropertyOrder({ "term", "queriedTerm", "type", "status", "errorCode", "weekly", "gender", "age" })
	record ElementItem(String term, String queriedTerm, String type, String status, String errorCode,
			List<TrendPoint> weekly, List<GroupPoint> gender, List<GroupPoint> age) {

	}

	/**
	 * 합성어 항목. {@code term}은 elements 그룹의 재료·형태 요소이고 {@code queriedTerm}이 조회한 합성어다.
	 * @param tried 확인해 본 합성어(지금은 {@code queriedTerm} 하나)
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	@JsonPropertyOrder({ "term", "queriedTerm", "type", "status", "errorCode", "tried", "weekly" })
	record CompoundItem(String term, String queriedTerm, String type, String status, String errorCode,
			List<String> tried, List<TrendPoint> weekly) {

	}

	/**
	 * 검색광고 월간 검색 수. 검색 수가 없으면(실패·값 없음) 키를 뺀다.
	 * @param kind {@code element}·{@code combination}·{@code compound}
	 * @param monthlyPc 정수 또는 {@code "< 10"}
	 * @param monthlyMobile 정수 또는 {@code "< 10"}
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	@JsonPropertyOrder({ "term", "kind", "status", "monthlyPc", "monthlyMobile" })
	record SearchVolume(String term, String kind, String status, Object monthlyPc, Object monthlyMobile) {

	}

}
