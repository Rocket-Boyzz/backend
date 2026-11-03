package com.naeilmarket.rocket.category.service;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.category.dto.CategoryPriceStatsResponse;
import com.naeilmarket.rocket.category.entity.Category;
import com.naeilmarket.rocket.category.persistence.CategoryPriceStat;
import com.naeilmarket.rocket.category.persistence.CategoryPriceStatQuery;
import com.naeilmarket.rocket.category.persistence.CategoryRepository;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;

/**
 * 카테고리 가격 참고 통계(Jira ROC-123·124, ai {@code docs/data/category-price-stat.md}, ADR 2026-11-03-category-price-stats).
 * 서버가 기존 상품 가격으로 계산하고 AI 서버를 부르지 않는다.
 *
 * <p>
 * 조회할 때 계산한다. 가장 최근 행이 없거나, 산식 버전이 다르거나, 그 행의 계산 시각 뒤에 표본 후보(그 카테고리의 기존 상품)가 추가되거나
 * 바뀌었으면 다시 계산해 새 행을 넣고 돌려준다. 아니면 가장 최근 행을 그대로 준다.
 *
 * <p>
 * 동시 요청이 둘 다 다시 계산하면 같은 내용의 행이 두 개 들어간다. 다음 조회는 그중 가장 최근 행을 고르므로 응답이 틀리지 않아 잠그지
 * 않는다(사용자 결정).
 *
 * <p>
 * 통계를 낼 수 없으면(표본 5개 미만, 기존 상품이 없는 카테고리 포함) 임의 가격을 만들지 않고 {@code insufficient}와 표본 수로 알린다
 * (ADR-014, ROC-124). 공급처(적재) 실패는 요청 시점에 알 수 없어 따로 구분하지 않는다.
 */
@Service
public class CategoryPriceStatService {

	/** ai 문서 3절의 산식 버전. 산식을 바꾸면 이 값을 바꾸고, 그 뒤 첫 조회 때 카테고리마다 다시 계산된다. */
	public static final String METHOD_VERSION = "v1-per100-median-iqr";

	/** 이 수 이상이면 ok, 미만이면 insufficient(ai 문서 3절·8절). */
	public static final int MIN_SAMPLE_COUNT = 5;

	private final CategoryRepository categories;

	private final CategoryPriceStatQuery query;

	CategoryPriceStatService(CategoryRepository categories, CategoryPriceStatQuery query) {
		this.categories = categories;
		this.query = query;
	}

	/**
	 * @param categoryId 경로의 값 그대로. int 범위의 10진 정수여야 한다
	 * @throws BusinessException 정수가 아니거나 세부 카테고리(depth 3)가 아니면 400 {@code INVALID_INPUT}
	 * ({@code details.fields} categoryId), 없는 카테고리면 404 {@code NOT_FOUND}
	 */
	@Transactional
	public CategoryPriceStatsResponse get(String categoryId) {
		int id = parseCategoryId(categoryId);
		Category category = this.categories.findById(id)
			.orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "카테고리를 찾을 수 없습니다.", Map.of()));
		if (!category.isLeaf()) {
			throw invalidCategoryId("세부 카테고리를 선택해 주세요.");
		}
		CategoryPriceStat stat = this.query.findLatest(id)
			.filter((latest) -> METHOD_VERSION.equals(latest.methodVersion()))
			.filter((latest) -> !this.query.hasCandidateChangedSince(id, latest.computedAt()))
			.orElseGet(() -> this.query.computeAndInsert(id, METHOD_VERSION, MIN_SAMPLE_COUNT));
		return CategoryPriceStatsResponse.of(id, stat, category.getAmountUnit());
	}

	/**
	 * 10진 정수만 받는다. Spring의 숫자 변환({@code @PathVariable int})은 {@code 0x10}·{@code #10}도 16진으로 읽어 쓰지 않는다.
	 */
	private static int parseCategoryId(String value) {
		try {
			return Integer.parseInt(value);
		}
		catch (NumberFormatException ex) {
			throw invalidCategoryId("카테고리 ID는 정수로 입력해 주세요.");
		}
	}

	private static BusinessException invalidCategoryId(String reason) {
		return new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
				Map.of("fields", List.of(Map.of("field", "categoryId", "reason", reason))));
	}

}
