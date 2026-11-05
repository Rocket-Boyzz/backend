package com.naeilmarket.rocket.dashboard.service;

import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.CategoryBaselineCounts;

/**
 * 같은 세부 카테고리 비교 상품의 합(공통 ADR-049 제안, ADR 2026-11-04-dashboard-category-baseline). SQL이 센 값({@link CategoryBaselineCounts})에서 만든다.
 * 상품별 값은 비공개라 합만 들고 있다.
 * @param categoryName 세부 카테고리 이름(응답 {@code categoryName})
 * @param existing 기존 상품의 상품별 고유 수 합
 * @param tests 다른 기업 테스트 상품의 상품별 고유 수 합. 조회자가 있는 다른 기업이 {@link #MIN_TEST_COMPANIES}곳 미만이면 {@code null}
 */
public record CategoryComparison(String categoryName, Sums existing, Sums tests) {

	/**
	 * 테스트 상품 평균을 내는 데 필요한 다른 기업 수. 기간 안 고유 조회자가 1명 이상인 테스트 상품의 서로 다른 기업이 이 수 미만이면 평균이 한 기업의 값이 되어
	 * 드러나므로 내지 않는다(ADR-049: 다른 기업 2곳 이상). 개인정보 규칙이라 설정으로 두지 않는다.
	 */
	public static final int MIN_TEST_COMPANIES = 2;

	/**
	 * 상품마다 센 고유 수의 합. 평균 = {@code uniqueBuyers} ÷ {@code uniqueViewers}.
	 * @param uniqueViewers 상품별 고유 조회자({@code product_view})의 합
	 * @param uniqueBuyers 상품별 고유 구매자({@code virtual_purchase})의 합
	 */
	public record Sums(long uniqueViewers, long uniqueBuyers) {
	}

	public static CategoryComparison of(String categoryName, CategoryBaselineCounts counts) {
		Sums tests = (counts.testCompanies() >= MIN_TEST_COMPANIES)
				? new Sums(counts.testViewers(), counts.testBuyers()) : null;
		return new CategoryComparison(categoryName, new Sums(counts.existingViewers(), counts.existingBuyers()),
				tests);
	}

}
