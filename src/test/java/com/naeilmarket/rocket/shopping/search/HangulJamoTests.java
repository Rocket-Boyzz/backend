package com.naeilmarket.rocket.shopping.search;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-284: 한글 음절을 초성·중성·종성 자모로 풀어 편집 거리를 구하는 로직을 DB 없이 확인한다.
 */
class HangulJamoTests {

	@Test
	@DisplayName("ROC-284: 음절을 초성·중성·종성 순으로 풀고, 종성이 없으면 자모를 하나 덜 낸다")
	void decomposeSyllables() {
		assertThat(HangulJamo.decompose("떡")).isEqualTo("ㄸㅓㄱ");
		assertThat(HangulJamo.decompose("가")).isEqualTo("ㄱㅏ");
		assertThat(HangulJamo.decompose("볶이")).isEqualTo("ㅂㅗㄲㅇㅣ");
	}

	@Test
	@DisplayName("ROC-284: 겹받침·겹모음도 자모 하나로 센다")
	void compoundJamoCountAsOne() {
		assertThat(HangulJamo.decompose("값")).isEqualTo("ㄱㅏㅄ");
		assertThat(HangulJamo.decompose("왜")).isEqualTo("ㅇㅙ");
	}

	@Test
	@DisplayName("ROC-284: 한글이 아닌 글자와 낱자 자모는 그대로 한 단위다")
	void nonSyllablesPassThrough() {
		assertThat(HangulJamo.decompose("a1-")).isEqualTo("a1-");
		assertThat(HangulJamo.decompose("ㅂ")).isEqualTo("ㅂ");
		assertThat(HangulJamo.length("떡볶이")).isEqualTo(8);
		assertThat(HangulJamo.length("😀")).isEqualTo(1);
		assertThat(HangulJamo.length("")).isZero();
	}

	@Test
	@DisplayName("ROC-284: 한글 음절 11,172개는 모두 서로 다른 2~3자모로 풀린다(자모 표가 어긋나지 않았다)")
	void everySyllableDecomposesDistinctly() {
		Set<String> seen = new HashSet<>();
		for (int code = 0xAC00; code <= 0xD7A3; code++) {
			String jamo = HangulJamo.decompose(String.valueOf((char) code));
			assertThat(jamo.length()).as("U+%04X", code).isBetween(2, 3);
			assertThat(seen.add(jamo)).as("U+%04X -> %s", code, jamo).isTrue();
		}
		assertThat(seen).hasSize(11_172);
	}

	@ParameterizedTest(name = "{0} / {1} = {2}")
	@CsvSource({ "떡볶이,떡볶이,0", "가,각,1", "교자,고자,1", "떡볶이,떡뽁이,2", "수박,수밖,1", "수박,소박,1", "수박,스프,4", "apple,apply,1",
			"appel,apple,2", "abc,,3", ",abc,3", "kitten,sitting,3" })
	@DisplayName("ROC-284: 자모 단위 Levenshtein 거리(삽입·삭제·치환 각 1)이고 순서를 바꿔도 같다")
	void distance(String a, String b, int expected) {
		String left = (a == null) ? "" : a;
		String right = (b == null) ? "" : b;
		assertThat(HangulJamo.distance(left, right)).isEqualTo(expected);
		assertThat(HangulJamo.distance(right, left)).isEqualTo(expected);
	}

	@Test
	@DisplayName("ROC-284: 떡뽁이와 떡볶이는 ㅃ/ㅂ(초성)과 ㄱ/ㄲ(종성) 두 자모 차이이고 떡볶이는 8자모라 허용 거리 2 안이다")
	void ddeokbokkiTypoIsTwoJamoApart() {
		assertThat(HangulJamo.distance("떡뽁이", "떡볶이")).isEqualTo(2);
		assertThat(HangulJamo.length("떡볶이")).isGreaterThan(6);
	}

}
