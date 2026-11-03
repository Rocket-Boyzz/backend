package com.naeilmarket.rocket.category.service;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.category.dto.CategoryPriceStatsResponse;
import com.naeilmarket.rocket.category.entity.Category;
import com.naeilmarket.rocket.category.persistence.CategoryPriceStat;
import com.naeilmarket.rocket.category.persistence.CategoryPriceStatQuery;
import com.naeilmarket.rocket.category.persistence.CategoryPriceStatValues;
import com.naeilmarket.rocket.category.persistence.CategoryRepository;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;

/**
 * 카테고리 가격 참고 통계(Jira ROC-123·124, ai {@code docs/data/category-price-stat.md}, ADR 2026-11-03-category-price-stats).
 * 서버가 기존 상품 가격으로 계산하고 AI 서버를 부르지 않는다.
 *
 * <p>
 * 조회할 때마다 지금 표본으로 계산하고 가장 최근 행과 비교한다. 행이 없거나, 산식 버전이 다르거나, 계산 결과(상태·표본 수·네 가격·표본
 * 상품 ID)가 다르면 새 행을 넣고 돌려준다. 같으면 저장된 행(그 행의 계산 시각)을 그대로 준다. 상품 시각을 보지 않으므로 상품 추가·수정·삭제,
 * 카테고리 이동, 카테고리 단위 변경이 모두 다음 조회에 반영된다.
 *
 * <p>
 * 동시 요청이 둘 다 새 행을 넣으면 같은 내용의 행이 두 개 생긴다. 다음 조회는 그중 가장 최근 행을 고르고 내용이 같으므로 응답이 틀리지
 * 않아 잠그지 않는다.
 *
 * <p>
 * 통계를 낼 수 없으면(표본 5개 미만, 기존 상품이 없는 카테고리 포함) 임의 가격을 만들지 않고 {@code insufficient}와 표본 수로 알린다
 * (ADR-014, ROC-124). 공급처(적재) 실패는 요청 시점에 알 수 없어 따로 구분하지 않는다.
 */
@Service
public class CategoryPriceStatService {

	/** ai 문서 3절의 산식 버전. 산식을 바꾸면 이 값을 바꾸고, 그 뒤 첫 조회 때 카테고리마다 새 행이 생긴다. */
	public static final String METHOD_VERSION = "v1-per100-median-iqr";

	/** 이 수 이상이면 ok, 미만이면 insufficient(ai 문서 3절·8절). */
	public static final int MIN_SAMPLE_COUNT = 5;

	/**
	 * ASCII 10진 정수(앞의 {@code -} 허용, 장보기 목록 categoryId와 같음). {@link Integer#parseInt}만 쓰면 {@code +5}와 전각 숫자
	 * {@code ５}도 받아들인다.
	 */
	private static final Pattern DECIMAL_INTEGER = Pattern.compile("-?[0-9]+");

	private final CategoryRepository categories;

	private final CategoryPriceStatQuery query;

	CategoryPriceStatService(CategoryRepository categories, CategoryPriceStatQuery query) {
		this.categories = categories;
		this.query = query;
	}

	/**
	 * @param categoryId 경로의 값 그대로. int 범위의 ASCII 10진 정수여야 한다
	 * @throws BusinessException 정수가 아니면 400 {@code INVALID_INPUT}({@code details.fields} categoryId), 없는 카테고리면 404
	 * {@code NOT_FOUND}, 세부 카테고리(depth 3)가 아니면 400 {@code NOT_LEAF_CATEGORY}
	 */
	@Transactional
	public CategoryPriceStatsResponse get(String categoryId) {
		int id = parseCategoryId(categoryId);
		Category category = this.categories.findById(id)
			.orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "카테고리를 찾을 수 없습니다.", Map.of()));
		if (!category.isLeaf()) {
			throw new BusinessException(ErrorCode.NOT_LEAF_CATEGORY);
		}
		CategoryPriceStatValues current = this.query.compute(id, MIN_SAMPLE_COUNT);
		CategoryPriceStat stat = this.query.findLatest(id)
			.filter((latest) -> METHOD_VERSION.equals(latest.methodVersion()) && current.equals(latest.values()))
			.orElseGet(() -> this.query.insert(id, current, METHOD_VERSION));
		return CategoryPriceStatsResponse.of(id, stat, category.getAmountUnit());
	}

	private static int parseCategoryId(String value) {
		if (value == null || !DECIMAL_INTEGER.matcher(value).matches()) {
			throw invalidCategoryId();
		}
		try {
			return Integer.parseInt(value);
		}
		catch (NumberFormatException ex) {
			// 패턴은 맞지만 int 범위를 넘는 값(2147483648 등)
			throw invalidCategoryId();
		}
	}

	private static BusinessException invalidCategoryId() {
		return new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
				Map.of("fields", List.of(Map.of("field", "categoryId", "reason", "카테고리 ID는 정수로 입력해 주세요."))));
	}

}
