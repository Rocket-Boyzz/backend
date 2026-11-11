package com.naeilmarket.rocket.shopping.search;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-284: 한 번의 검색에 쓸 검색어 묶음(카테고리 이름 일치에 쓰는 검색어 거르기)을 DB 없이 확인한다.
 */
class SearchTermsTests {

	private static final SynonymDictionary SYNONYMS = SynonymDictionary
		.fromLines(List.of("라면,라멘", "만두,교자,딤섬", "식품,푸드"));

	@Test
	@DisplayName("ROC-284: 상품명·keywords에는 원래 검색어와 동의어 변형을, 카테고리 이름에는 2자 이상 변형을 쓴다")
	void usesVariantsForNamesAndCategories() {
		SearchTerms terms = SearchTerms.of("봉지라면", SYNONYMS);

		assertThat(terms.variants()).containsExactly("봉지라면", "봉지라멘");
		assertThat(terms.categoryVariants()).containsExactly("봉지라면", "봉지라멘");
	}

	@Test
	@DisplayName("ROC-284: 검색어가 1글자면 카테고리 이름 검색어가 없다")
	void oneCharacterQueryHasNoCategoryVariants() {
		SearchTerms terms = SearchTerms.of("면", SYNONYMS);

		assertThat(terms.variants()).containsExactly("면");
		assertThat(terms.categoryVariants()).isEmpty();
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "식품", "기타", "일반", "세트", "간편", "조리", "냉동", "재료", "요리" })
	@DisplayName("ROC-284: 일반어만으로는 카테고리 이름 검색어가 되지 않는다(상품명·keywords 검색은 그대로)")
	void genericWordAloneDoesNotMatchCategoryNames(String word) {
		assertThat(SearchTerms.GENERIC_CATEGORY_WORDS).contains(word);

		SearchTerms terms = SearchTerms.of(word, SynonymDictionary.fromLines(List.of("라면,라멘")));

		assertThat(terms.variants()).containsExactly(word);
		assertThat(terms.categoryVariants()).isEmpty();
	}

	@Test
	@DisplayName("ROC-284: 동의어 변형이 일반어면 그 변형만 카테고리 이름 검색어에서 빠진다")
	void genericVariantIsDroppedFromCategoryVariants() {
		SearchTerms terms = SearchTerms.of("푸드", SYNONYMS);

		assertThat(terms.variants()).containsExactly("푸드", "식품");
		assertThat(terms.categoryVariants()).containsExactly("푸드");
	}

	@Test
	@DisplayName("ROC-284: 일반어가 들어 있어도 일반어만이 아니면 카테고리 이름 검색어다(기타과자, 냉동만두)")
	void queryContainingGenericWordIsNotExcluded() {
		assertThat(SearchTerms.of("기타과자", SYNONYMS).categoryVariants()).containsExactly("기타과자");
		assertThat(SearchTerms.of("냉동만두", SYNONYMS).categoryVariants()).contains("냉동만두", "냉동교자", "냉동딤섬");
	}

}
