package com.naeilmarket.rocket.shopping.search;

import java.util.List;
import java.util.Set;

/**
 * 한 번의 검색에 쓸 정규화한 검색어들(ROC-284).
 *
 * @param variants 상품명·keywords 부분 일치에 쓸 검색어. 원래 검색어가 첫째이고 그 뒤에 동의어 변형이 온다. 하나라도 들어 있으면 일치
 * @param categoryVariants 세부 카테고리(depth 3) 이름 낱말이 이 값과 같거나 이 값으로 끝나는지 볼 검색어. 원래 검색어가 2자 이상일 때만 채우고
 * (1글자로 대량 일치하는 것을 막는다), 변형 중에서도 2자 이상이고 일반어({@link #GENERIC_CATEGORY_WORDS})가 아닌 것만 담는다.
 * 비어 있으면 카테고리 이름은 보지 않는다
 */
public record SearchTerms(List<String> variants, List<String> categoryVariants) {

	/** 카테고리 이름 일치를 쓰는 검색어의 최소 글자 수. */
	static final int MIN_CATEGORY_QUERY_LENGTH = 2;

	/**
	 * 이 낱말만으로는 카테고리 이름 일치를 하지 않는다. 카테고리 이름 곳곳에 들어 있는 일반어라(기타냉동/간편조리식품, 일반스낵, 기타과자,
	 * 과자/쿠키세트, 세트요리, 빙수/기타재료 …) 검색어가 이것뿐이면 상관없는 카테고리 상품이 한꺼번에 나온다. 기타과자·냉동만두처럼 일반어가
	 * 다른 말과 함께 있는 검색어는 막지 않는다. 상품명·keywords 일치에는 영향이 없다. 카테고리 시드(V12)를 보고 정했고, 시드가 바뀌면
	 * 다시 본다.
	 */
	public static final Set<String> GENERIC_CATEGORY_WORDS = Set.of("기타", "일반", "식품", "세트", "간편", "조리", "냉동", "재료", "요리",
			"가공", "가공식품", "냉동식품", "조리식품", "간편식", "식재료", "기본", "전체", "종류");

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
					.filter((variant) -> SearchText.length(variant) >= MIN_CATEGORY_QUERY_LENGTH
						&& !GENERIC_CATEGORY_WORDS.contains(variant))
					.toList();
		return new SearchTerms(variants, categoryVariants);
	}

}
