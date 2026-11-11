package com.naeilmarket.rocket.shopping.search;

import java.util.List;

/**
 * 한 번의 검색에 쓸 정규화한 검색어들(ROC-284).
 *
 * @param variants 상품명·keywords 부분 일치에 쓸 검색어. 원래 검색어가 첫째이고 그 뒤에 동의어 변형이 온다. 하나라도 들어 있으면 일치
 * @param categoryVariants 카테고리 이름 낱말이 이 값을 포함하는지 볼 검색어. 원래 검색어가 2자 이상일 때만 채우고(1글자로 대량 일치하는 것을
 * 막는다), 변형 중에서도 2자 이상인 것만 담는다. 비어 있으면 카테고리 이름은 보지 않는다
 */
public record SearchTerms(List<String> variants, List<String> categoryVariants) {

	/** 카테고리 이름 일치를 쓰는 검색어의 최소 글자 수. */
	static final int MIN_CATEGORY_QUERY_LENGTH = 2;

	public SearchTerms {
		variants = List.copyOf(variants);
		categoryVariants = List.copyOf(categoryVariants);
	}

	/**
	 * @param normalizedQuery {@link SearchText#normalize}를 거친, 비어 있지 않은 검색어
	 */
	public static SearchTerms of(String normalizedQuery, SynonymDictionary synonyms) {
		List<String> variants = synonyms.expand(normalizedQuery);
		List<String> categoryVariants = (SearchText.length(normalizedQuery) < MIN_CATEGORY_QUERY_LENGTH) ? List.of()
				: variants.stream()
					.filter((variant) -> SearchText.length(variant) >= MIN_CATEGORY_QUERY_LENGTH)
					.toList();
		return new SearchTerms(variants, categoryVariants);
	}

}
