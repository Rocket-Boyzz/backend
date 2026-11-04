package com.naeilmarket.rocket.dashboard.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.CategoryBaselineCounts;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-199 카테고리 비교 값 만들기(공통 ADR-049 제안): 테스트 상품 평균은 기간 안 고유 조회자가 1명 이상인 테스트 상품의 서로 다른 다른 기업이 2곳 이상일 때만
 * 낸다. 한 기업 값이 그대로 드러나는 것을 막으려는 규칙이다(상품별·기업별 값은 응답에 없다).
 */
class CategoryComparisonTests {

	@Test
	@DisplayName("ROC-199: 다른 기업이 2곳 이상이면 기존 상품과 테스트 상품의 합을 모두 담는다")
	void twoCompaniesIncludeTestProducts() {
		CategoryComparison comparison = CategoryComparison.of("파이/케익", new CategoryBaselineCounts(100, 20, 50, 10, 2));

		assertThat(comparison.categoryName()).isEqualTo("파이/케익");
		assertThat(comparison.existing()).isEqualTo(new CategoryComparison.Sums(100, 20));
		assertThat(comparison.tests()).isEqualTo(new CategoryComparison.Sums(50, 10));
	}

	@Test
	@DisplayName("ROC-199: 다른 기업이 1곳이거나 0곳이면 테스트 상품 평균은 없다(null). 기존 상품 합은 그대로다")
	void fewerThanTwoCompaniesOmitTestProducts() {
		CategoryComparison one = CategoryComparison.of("파이/케익", new CategoryBaselineCounts(100, 20, 50, 10, 1));
		CategoryComparison none = CategoryComparison.of("파이/케익", new CategoryBaselineCounts(100, 20, 0, 0, 0));

		assertThat(one.tests()).isNull();
		assertThat(one.existing()).isEqualTo(new CategoryComparison.Sums(100, 20));
		assertThat(none.tests()).isNull();
	}

	@Test
	@DisplayName("ROC-199: 비교 상품이 없으면(NONE) 기존 상품 합은 0이고 테스트 상품 평균은 없다")
	void noneHasZeroExisting() {
		CategoryComparison comparison = CategoryComparison.of("파이/케익", CategoryBaselineCounts.NONE);

		assertThat(comparison.existing()).isEqualTo(new CategoryComparison.Sums(0, 0));
		assertThat(comparison.tests()).isNull();
	}

}
