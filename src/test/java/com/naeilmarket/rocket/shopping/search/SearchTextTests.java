package com.naeilmarket.rocket.shopping.search;

import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-284: 검색어·상품명 정규화(소문자, 공백 제거) 규칙을 DB 없이 확인한다.
 */
class SearchTextTests {

	@Test
	@DisplayName("ROC-284: 소문자로 바꾸고 공백을 모두 뺀다: '왕 교자'와 '왕교자'는 같은 값이다")
	void normalizeLowercasesAndRemovesWhitespace() {
		assertThat(SearchText.normalize("왕 교자")).isEqualTo("왕교자");
		assertThat(SearchText.normalize("왕교자")).isEqualTo("왕교자");
		assertThat(SearchText.normalize("Apple Juice")).isEqualTo("applejuice");
		assertThat(SearchText.normalize("  떡  볶이  ")).isEqualTo("떡볶이");
	}

	@Test
	@DisplayName("ROC-284: %·_·\\는 그대로 둔다(LIKE 이스케이프는 쿼리 쪽이 한다)")
	void normalizeKeepsLikeSpecialCharacters() {
		assertThat(SearchText.normalize("100% 할인_A\\B")).isEqualTo("100%할인_a\\b");
	}

	@Test
	@DisplayName("ROC-284: 탭·줄바꿈·NBSP·전각 공백 같은 모든 공백 문자를 뺀다")
	void normalizeRemovesEveryKindOfWhitespace() {
		assertThat(SearchText.normalize("왕\t교\n자 맛　집 끝\r")).isEqualTo("왕교자맛집끝");
		assertThat(SearchText.normalize("  　 ")).isEmpty();
	}

	@Test
	@DisplayName("ROC-284: SQL에 넘기는 공백 정규식은 Java 공백 판정(isWhitespace·isSpaceChar)과 BMP 전체에서 같다")
	void whitespaceRegexMatchesJavaDefinitionOverBmp() {
		Pattern pattern = Pattern.compile(SearchText.WHITESPACE_CLASS);
		for (int code = 0; code <= Character.MAX_VALUE; code++) {
			char ch = (char) code;
			boolean expected = Character.isWhitespace(ch) || Character.isSpaceChar(ch);
			assertThat(pattern.matcher(String.valueOf(ch)).matches()).as("U+%04X", code).isEqualTo(expected);
		}
	}

	@Test
	@DisplayName("ROC-284: 글자 수는 UTF-16 길이가 아니라 코드 포인트로 센다")
	void lengthCountsCodePoints() {
		assertThat(SearchText.length("떡볶이")).isEqualTo(3);
		assertThat(SearchText.length("a😀")).isEqualTo(2);
		assertThat(SearchText.length("")).isZero();
	}

}
