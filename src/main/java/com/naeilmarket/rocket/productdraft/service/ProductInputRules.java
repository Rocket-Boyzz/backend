package com.naeilmarket.rocket.productdraft.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import tools.jackson.databind.JsonNode;

import com.naeilmarket.rocket.category.entity.Category;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;

/**
 * 기업이 입력한 상품 정보의 검사 규칙. 수정본 저장({@link ProductDraftService})과 상품 설명 초안 생성 접수
 * ({@code IntroDraftService}, ROC-196)가 같은 값·문구·오류 코드로 검사하도록 한 곳에 둔다. 한쪽만 바꾸면 같은 입력이 화면마다 다르게
 * 거절되므로, 규칙을 바꿀 때는 두 API의 문서(README·ADR)를 함께 고친다.
 */
public final class ProductInputRules {

	/** 테스트 가격 하한(원). 미만이면 400 {@code INVALID_TEST_PRICE}. */
	public static final int MIN_TEST_PRICE = 100;

	/** 정리한 뒤의 키워드 개수 상한. 넘으면 400 {@code TOO_MANY_KEYWORDS}. */
	public static final int MAX_KEYWORDS = 10;

	/** 전체 중량의 소수 자릿수 상한. DB numeric(10,2)와 같다(ROC-180). */
	public static final int TOTAL_AMOUNT_SCALE = 2;

	/** 전체 중량 상한. DB numeric(10,2)에 들어가는 가장 큰 값이다(ROC-180). */
	public static final BigDecimal MAX_TOTAL_AMOUNT = new BigDecimal("99999999.99");

	// details.fields[].reason 문구. 화면이 그대로 보여 주므로 두 API가 같은 문구를 쓴다.

	public static final String NAME_REQUIRED = "상품명을 입력해 주세요.";

	public static final String CATEGORY_REQUIRED = "카테고리를 선택해 주세요.";

	public static final String PRICE_REQUIRED = "테스트 가격을 입력해 주세요.";

	public static final String TOTAL_AMOUNT_REQUIRED = "전체 중량을 입력해 주세요.";

	public static final String UNIT_LABEL_REQUIRED = "용량/구성을 입력해 주세요.";

	public static final String KEY_FEATURES_REQUIRED = "핵심 특징을 입력해 주세요.";

	public static final String CATEGORY_NOT_INTEGER = "카테고리 ID는 정수로 입력해 주세요.";

	public static final String PRICE_NOT_INTEGER = "테스트 가격은 원 단위 정수로 입력해 주세요.";

	// "둘째"는 TOTAL_AMOUNT_SCALE과 맞춘다.
	public static final String TOTAL_AMOUNT_INVALID = "전체 중량은 0보다 크고 " + MAX_TOTAL_AMOUNT.toPlainString()
			+ " 이하인 숫자(소수 둘째 자리까지)로 입력해 주세요.";

	public static final String CATEGORY_NOT_FOUND = "없는 카테고리입니다.";

	public static final String CATEGORY_NOT_LEAF = "세부 카테고리를 선택해 주세요.";

	private ProductInputRules() {
	}

	/**
	 * 전체 중량이 0보다 크고 {@value #TOTAL_AMOUNT_SCALE}자리 이하 소수이며 {@link #MAX_TOTAL_AMOUNT} 이하인 JSON 숫자면 그 값(scale 2),
	 * 아니면 비어 있다. 문자열("600")·불리언·배열·객체는 숫자로 바꾸지 않는다. 뒤쪽 0(600.50)과 지수 표기(6e2)는 같은 값으로 받는다.
	 * @param value 누락이 아닌 값({@link #isAbsent}가 아님)
	 */
	public static Optional<BigDecimal> parseTotalAmount(JsonNode value) {
		if (!value.isNumber()) {
			return Optional.empty();
		}
		BigDecimal amount = value.decimalValue();
		if (amount.signum() <= 0 || amount.compareTo(MAX_TOTAL_AMOUNT) > 0
				|| amount.stripTrailingZeros().scale() > TOTAL_AMOUNT_SCALE) {
			return Optional.empty();
		}
		return Optional.of(amount.setScale(TOTAL_AMOUNT_SCALE));
	}

	/**
	 * 키워드는 앞뒤 공백을 빼고 빈 값(null 포함)을 버린다. 순서·중복은 그대로 둔다. 개수 제한은 정리한 뒤의 개수로 본다.
	 */
	public static List<String> cleanKeywords(List<String> keywords) {
		if (keywords == null) {
			return List.of();
		}
		return keywords.stream().filter(Objects::nonNull).map(String::strip).filter((k) -> !k.isEmpty()).toList();
	}

	/**
	 * 카테고리가 수정본·상품에 쓸 수 있는 세부 카테고리(depth 3)인지. 쓸 수 있으면 비어 있고, 아니면 {@code details.fields}의
	 * {@code reason} 문구다.
	 */
	public static Optional<String> categoryProblem(Optional<Category> category) {
		if (category.isEmpty()) {
			return Optional.of(CATEGORY_NOT_FOUND);
		}
		if (!category.get().isLeaf()) {
			return Optional.of(CATEGORY_NOT_LEAF);
		}
		return Optional.empty();
	}

	/** 키가 없거나 JSON null. 문자열("")·소수 등 다른 값은 누락이 아니라 형식 오류로 본다. */
	public static boolean isAbsent(JsonNode value) {
		return value == null || value.isNull() || value.isMissingNode();
	}

	public static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

	public static Map<String, String> field(String name, String reason) {
		return Map.of("field", name, "reason", reason);
	}

	/** 400 {@code REQUIRED_FIELD_MISSING}, {@code details.fields}에 빠진 항목. */
	public static BusinessException requiredFieldMissing(List<Map<String, String>> fields) {
		return new BusinessException(ErrorCode.REQUIRED_FIELD_MISSING, ErrorCode.REQUIRED_FIELD_MISSING.message(),
				Map.of("fields", fields));
	}

	/** 400 {@code INVALID_INPUT}, {@code details.fields}에 틀린 항목. */
	public static BusinessException invalidInput(List<Map<String, String>> fields) {
		return new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
				Map.of("fields", fields));
	}

}
