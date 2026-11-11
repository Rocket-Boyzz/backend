package com.naeilmarket.rocket.shopping.search;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.naeilmarket.rocket.contentcheck.service.BannedTermMatcher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ROC-284: 동의어 사전 읽기와 검색어 변형(최대 개수 포함)을 DB·Spring 없이 확인한다.
 */
class SynonymDictionaryTests {

	private static SynonymDictionary dictionary(String... lines) {
		return SynonymDictionary.fromLines(List.of(lines));
	}

	// ===== 읽기 =====

	@Test
	@DisplayName("ROC-284: 빈 줄·# 주석·BOM을 건너뛰고, 낱말은 소문자·공백 없는 모양으로 읽는다")
	void parsesLines() {
		SynonymDictionary dictionary = dictionary("\uFEFF# 첫 줄은 주석", "", "  ", "만두, 교 자 ,딤섬", "  # 들여쓴 주석", "Snack,스낵");

		assertThat(dictionary.groups()).containsExactly(List.of("만두", "교자", "딤섬"), List.of("snack", "스낵"));
		assertThat(dictionary.words()).containsExactlyInAnyOrder("만두", "교자", "딤섬", "snack", "스낵");
	}

	@Test
	@DisplayName("ROC-284: 한 줄 안의 같은 낱말은 하나만 남기고, 빈 칸은 버린다")
	void dropsDuplicatesAndEmptyCells() {
		assertThat(dictionary("만두,,교자,만두, ").groups()).containsExactly(List.of("만두", "교자"));
	}

	@Test
	@DisplayName("ROC-284: 낱말이 하나뿐인 묶음이나 2자 미만 낱말은 기동 때 거부한다")
	void rejectsInvalidGroups() {
		assertThatThrownBy(() -> dictionary("만두")).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> dictionary("만두,만두")).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> dictionary("면,라면")).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("ROC-284: 만든 사전의 묶음·낱말·변형 목록은 바꿀 수 없다(불변)")
	void isImmutable() {
		SynonymDictionary dictionary = dictionary("만두,교자");

		assertThatThrownBy(() -> dictionary.groups().add(List.of("a", "b")))
			.isInstanceOf(UnsupportedOperationException.class);
		assertThatThrownBy(() -> dictionary.groups().get(0).add("딤섬")).isInstanceOf(UnsupportedOperationException.class);
		assertThatThrownBy(() -> dictionary.words().add("딤섬")).isInstanceOf(UnsupportedOperationException.class);
		assertThatThrownBy(() -> dictionary.expand("만두").add("x")).isInstanceOf(UnsupportedOperationException.class);
	}

	// ===== 변형 =====

	@Test
	@DisplayName("ROC-284: 낱말이 검색어 안에 있으면 같은 묶음의 다른 낱말로 바꾼 변형을 원래 검색어 다음에 낸다")
	void expandsWordInsideQuery() {
		SynonymDictionary dictionary = dictionary("만두,교자,딤섬,군만두,물만두");

		assertThat(dictionary.expand("고기만두")).containsExactly("고기만두", "고기교자", "고기딤섬", "고기군만두", "고기물만두");
		assertThat(dictionary.expand("교자")).containsExactly("교자", "만두", "딤섬", "군만두", "물만두");
	}

	@Test
	@DisplayName("ROC-284: 사전에 있는 낱말이 없으면 검색어 하나만 돌려준다")
	void noSynonymReturnsOnlyQuery() {
		assertThat(dictionary("만두,교자").expand("감자칩")).containsExactly("감자칩");
	}

	@Test
	@DisplayName("ROC-284: 같은 낱말이 여러 곳에 나오면 자리마다 하나씩 바꾼다(한 번에 한 곳)")
	void replacesOneOccurrenceAtATime() {
		assertThat(dictionary("만두,교자").expand("만두만두")).containsExactly("만두만두", "교자만두", "만두교자");
	}

	@Test
	@DisplayName("ROC-284: 서로 다른 묶음의 낱말이 함께 있으면 묶음마다 한 곳씩 바꾼다")
	void expandsDifferentGroups() {
		SynonymDictionary dictionary = dictionary("만두,교자", "라면,라멘");

		List<String> variants = dictionary.expand("만두라면");

		assertThat(variants).containsExactlyInAnyOrder("만두라면", "교자라면", "만두라멘");
		assertThat(variants.get(0)).isEqualTo("만두라면");
	}

	@Test
	@DisplayName("ROC-284: 한 낱말이 두 묶음에 있으면 두 묶음의 다른 낱말을 모두 쓴다")
	void wordInTwoGroups() {
		SynonymDictionary dictionary = dictionary("쿠키,비스킷", "쿠키,과자");

		assertThat(dictionary.expand("쿠키")).containsExactly("쿠키", "비스킷", "과자");
	}

	@Test
	@DisplayName("ROC-284: 검색어는 정규화한 형태(소문자·공백 없음)로 받고 사전 낱말도 같은 형태라 영문 낱말이 맞는다")
	void englishWordsMatchNormalizedQuery() {
		assertThat(dictionary("Snack,스낵").expand("potatosnack")).containsExactly("potatosnack", "potato스낵");
	}

	@Test
	@DisplayName("ROC-284: 변형은 원래 검색어를 포함해 최대 MAX_VARIANTS개이고 원래 검색어가 항상 첫째다")
	void capsVariants() {
		List<String> words = new ArrayList<>();
		for (int i = 0; i < 50; i++) {
			words.add("낱말" + (char) ('가' + i));
		}
		SynonymDictionary dictionary = dictionary(String.join(",", words));

		List<String> variants = dictionary.expand("앞낱말가뒤");

		assertThat(variants).hasSize(SynonymDictionary.MAX_VARIANTS);
		assertThat(variants.get(0)).isEqualTo("앞낱말가뒤");
		assertThat(variants).doesNotHaveDuplicates();
		// 같은 입력이면 같은 변형이 같은 순서로 나온다(어느 것이 잘리는지도 정해져 있다).
		assertThat(dictionary.expand("앞낱말가뒤")).isEqualTo(variants);
	}

	@Test
	@DisplayName("ROC-284: 긴 낱말부터 바꿔서 상한에 걸려도 구체적인 변형이 먼저 남는다")
	void longerWordsFirst() {
		SynonymDictionary dictionary = dictionary("군만두,왕만두", "만두,교자");

		assertThat(dictionary.expand("군만두")).containsExactly("군만두", "왕만두", "군교자");
	}

	// ===== 실제 사전 파일 =====

	@Test
	@DisplayName("ROC-284: search/synonyms.csv는 낱말 2개 이상인 묶음 20개 안팎이고 만두·교자를 서로 찾는다")
	void shippedDictionaryLoads() throws IOException {
		SynonymDictionary dictionary = shipped();

		assertThat(dictionary.groups()).hasSizeBetween(15, 30);
		assertThat(dictionary.groups()).allSatisfy((group) -> assertThat(group).hasSizeGreaterThanOrEqualTo(2));
		assertThat(dictionary.expand("만두")).contains("교자", "딤섬");
		assertThat(dictionary.expand("교자")).contains("만두");
		assertThat(dictionary.expand("고기만두")).contains("고기교자", "고기딤섬");
		assertThat(dictionary.expand("라면")).contains("라멘");
		assertThat(dictionary.expand("소시지")).contains("소세지");
	}

	@Test
	@DisplayName("ROC-284: 군만두·물만두처럼 만두의 하위 낱말은 사전에 없다('만두' 부분 일치로 이미 찾힌다)")
	void shippedDictionaryHasNoHyponyms() throws IOException {
		SynonymDictionary dictionary = shipped();

		assertThat(dictionary.words()).doesNotContain("군만두", "물만두");
		assertThat(dictionary.expand("만두")).containsExactly("만두", "교자", "딤섬");
	}

	@Test
	@DisplayName("ROC-284: TC-SHOP-004 예시 검색어(감자·옥수수·apple·수박)와 겹치는 낱말은 사전에 없다")
	void shippedDictionaryDoesNotTouchTcShop004Words() throws IOException {
		SynonymDictionary dictionary = shipped();
		Set<String> words = dictionary.words();

		for (String query : List.of("감자", "옥수수", "apple", "수박", "감자칩", "옥수수칩", "apple주스")) {
			assertThat(dictionary.expand(query)).as(query).containsExactly(query);
		}
		assertThat(words).noneMatch((word) -> word.contains("감자") || word.contains("옥수수") || word.contains("apple")
				|| word.contains("수박"));
	}

	@Test
	@DisplayName("ROC-284: 사전 낱말에는 금지어 목록의 브랜드명이 없다(BR-003)")
	void shippedDictionaryHasNoBrandNames() throws IOException {
		BannedTermMatcher banned = BannedTermMatcher.fromLines(readLines("content-check/banned-terms.txt"));

		for (String word : shipped().words()) {
			assertThat(banned.find("word", word)).as(word).isEmpty();
		}
	}

	private static SynonymDictionary shipped() throws IOException {
		return SynonymDictionary.fromLines(readLines("search/synonyms.csv"));
	}

	private static List<String> readLines(String resource) throws IOException {
		try (InputStream in = SynonymDictionaryTests.class.getClassLoader().getResourceAsStream(resource)) {
			assertThat(in).as(resource).isNotNull();
			return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
		}
	}

}
