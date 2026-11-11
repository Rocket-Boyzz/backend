package com.naeilmarket.rocket.shopping.search;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Random;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-284: 오타 교정어 선택(허용 거리 경계, 동점 처리, 2자 미만)을 DB 없이 확인한다.
 */
class TypoCorrectorTests {

	/** 가장 가까운 첫 후보. */
	private static Optional<String> correct(String query, List<String> priority, List<String> others) {
		return TypoCorrector.candidates(query, priority, others).stream().findFirst();
	}

	@Test
	@DisplayName("ROC-284: 후보는 가까운 순서로 최대 3개까지 낸다")
	void candidatesAreOrderedAndLimitedToThree() {
		// 수박(5자모, 허용 1)과 거리 1: 수밖·수막·수빡·소박·수학, 거리 2는 후보가 아니다.
		List<String> priority = List.of("수학", "수빡", "소박", "수막", "수밖", "소밖");

		assertThat(TypoCorrector.MAX_CANDIDATES).isEqualTo(3);
		assertThat(TypoCorrector.candidates("수박", priority, List.of())).containsExactly("소박", "수막", "수밖");
	}

	@Test
	@DisplayName("ROC-284: 후보가 3개보다 적으면 있는 만큼만 내고, 거리가 다르면 가까운 것이 먼저다")
	void candidatesCanBeFewerThanThree() {
		assertThat(TypoCorrector.candidates("abcdefgh", List.of("abcdefxx"), List.of("abcdefgx")))
			.containsExactly("abcdefgx", "abcdefxx");
		assertThat(TypoCorrector.candidates("수박", List.of("스프"), List.of())).isEmpty();
	}

	@Test
	@DisplayName("ROC-284: 검색어가 이미 아는 낱말이면 후보가 없다")
	void knownWordHasNoCandidates() {
		assertThat(TypoCorrector.candidates("교자", List.of("교자", "고자", "교잔"), List.of())).isEmpty();
	}

	@Test
	@DisplayName("ROC-284: TC-SHOP-004 예시처럼 가까운 낱말이 없으면 교정하지 않는다(수박은 사전·상품명 낱말과 거리 2 이상)")
	void noCloseWordMeansNoCorrection() {
		List<String> dictionary = List.of("만두", "교자", "딤섬", "라면", "스낵", "과자", "소시지", "피자", "쿠키");
		List<String> productWords = List.of("qa", "감자칩", "옥수수칩", "apple", "주스", "감자맛", "유기농", "사과", "상품");

		assertThat(TypoCorrector.candidates("수박", dictionary, productWords)).isEmpty();
	}

	@Test
	@DisplayName("ROC-284: 2글자 검색어도 자모 1개 차이면 고친다(수박 -> 수밖)")
	void twoCharacterQueryIsCorrectedAtDistanceOne() {
		assertThat(correct("수박", List.of(), List.of("수밖"))).contains("수밖");
	}

	@ParameterizedTest(name = "자모 {0}개 -> 허용 거리 {1}")
	@CsvSource({ "0,1", "1,1", "5,1", "6,1", "7,2", "8,2", "30,2" })
	@DisplayName("ROC-284: 허용 거리는 검색어 자모 수 6 이하면 1, 그보다 길면 2다")
	void allowedDistance(int jamoCount, int expected) {
		assertThat(TypoCorrector.allowedDistance(jamoCount)).isEqualTo(expected);
	}

	@Test
	@DisplayName("ROC-284: 떡뽁이는 자모 2개 차이라(8자모, 허용 2) 떡볶이로 고친다")
	void correctsDdeokbokkiTypo() {
		assertThat(correct("떡뽁이", List.of("떡볶이", "떡볶기", "피자"), List.of())).contains("떡볶이");
	}

	@Test
	@DisplayName("ROC-284: 6자모 이하 검색어는 거리 1까지만 고친다(경계)")
	void shortQueryAllowsOnlyDistanceOne() {
		// 수박 = 5자모. 수밖는 1, 소밖은 2.
		assertThat(correct("수박", List.of("수밖"), List.of())).contains("수밖");
		assertThat(correct("수박", List.of("소밖"), List.of())).isEmpty();
		// 소시지 = 정확히 6자모. 소세지는 1, 수세지는 2.
		assertThat(HangulJamo.length("소시지")).isEqualTo(6);
		assertThat(correct("소시지", List.of("소세지"), List.of())).contains("소세지");
		assertThat(correct("소시지", List.of("수세지"), List.of())).isEmpty();
	}

	@Test
	@DisplayName("ROC-284: 7자모 이상 검색어는 거리 2까지 고치고 3부터는 고치지 않는다(경계)")
	void longQueryAllowsDistanceTwo() {
		assertThat(HangulJamo.length("만두피")).isEqualTo(7);
		assertThat(HangulJamo.distance("만두피", "만두프")).isEqualTo(1);
		assertThat(HangulJamo.distance("만두피", "만투프")).isEqualTo(2);
		assertThat(HangulJamo.distance("만두피", "민투프")).isEqualTo(3);
		assertThat(correct("만두피", List.of("만투프"), List.of())).contains("만투프");
		assertThat(correct("만두피", List.of("민투프"), List.of())).isEmpty();
	}

	@Test
	@DisplayName("ROC-284: 검색어가 2자 미만이면 가까운 낱말이 있어도 고치지 않는다")
	void queryUnderTwoCharactersIsNotCorrected() {
		assertThat(correct("면", List.of("먼", "면류"), List.of("민"))).isEmpty();
		assertThat(correct("", List.of("만두"), List.of())).isEmpty();
	}

	@Test
	@DisplayName("ROC-284: 검색어가 이미 아는 낱말(거리 0)이면 다른 낱말이 가까워도 고치지 않는다")
	void knownWordIsNotCorrected() {
		assertThat(correct("교자", List.of("교자", "고자"), List.of())).isEmpty();
		assertThat(correct("교자", List.of("고자"), List.of("교자"))).isEmpty();
	}

	@Test
	@DisplayName("ROC-284: 한글이 아닌 낱말도 같은 방식으로 비교한다(자리가 바뀐 글자는 2로 센다)")
	void correctsNonHangul() {
		assertThat(correct("appel", List.of(), List.of("apple"))).isEmpty();
		assertThat(correct("applee", List.of(), List.of("apple"))).contains("apple");
	}

	@Test
	@DisplayName("ROC-284: 후보가 없으면 빈 값이다")
	void noCandidate() {
		assertThat(correct("zzqqxxww", List.of("만두", "교자"), List.of("감자칩", "유기농"))).isEmpty();
		assertThat(correct("만두", List.of(), List.of())).isEmpty();
	}

	@Test
	@DisplayName("ROC-284: 거리가 다르면 가까운 낱말이 이긴다(동의어·카테고리 낱말이어도 먼 것은 진다)")
	void closerDistanceBeatsPriority() {
		assertThat(correct("abcdefgh", List.of("abcdefxx"), List.of("abcdefgx"))).contains("abcdefgx");
	}

	@Test
	@DisplayName("ROC-284: 거리가 같으면 동의어·카테고리 낱말이 상품명 낱말보다 먼저다")
	void priorityWordsWinTies() {
		assertThat(correct("수박", List.of("수밖"), List.of("수막"))).contains("수밖");
		assertThat(correct("수박", List.of("수막"), List.of("수밖"))).contains("수막");
		// 같은 낱말이 양쪽에 있어도 우선 쪽으로 센다.
		assertThat(correct("수박", List.of("수막"), List.of("수막", "수밖"))).contains("수막");
	}

	@Test
	@DisplayName("ROC-284: 거리와 우선순위가 같으면 길이 차이가 작은 낱말이, 그것도 같으면 사전순이 먼저다")
	void lengthDifferenceThenAlphabetical() {
		// 거리 1: abcdefgx(치환, 길이 차 0), abcdefg(삭제, 길이 차 1)
		assertThat(correct("abcdefgh", List.of(), List.of("abcdefg", "abcdefgx"))).contains("abcdefgx");
		assertThat(correct("abcdefgh", List.of(), List.of("abcdefgy", "abcdefgx"))).contains("abcdefgx");
	}

	@Test
	@DisplayName("ROC-284: 후보를 넘기는 순서와 중복에 상관없이 같은 교정어를 고른다(결정적)")
	void independentOfInputOrder() {
		List<String> priority = new ArrayList<>(List.of("수밖", "수막", "수빡", "수박이", "소박"));
		List<String> others = new ArrayList<>(List.of("수낙", "수밖", "수학"));
		// 거리 1인 후보 중 우선 낱말이고, 길이 차가 같고, 사전순으로 가장 앞선다.
		assertThat(correct("수박", priority, others)).contains("소박");

		for (int seed = 0; seed < 20; seed++) {
			Collections.shuffle(priority, new Random(seed));
			Collections.shuffle(others, new Random(seed + 100));
			assertThat(correct("수박", priority, others)).contains("소박");
		}
	}

	@Test
	@DisplayName("ROC-284: 후보 낱말의 글자 수 범위는 자모 거리 한계로 정한다(낱말 하나의 자모는 글자 수의 1~3배)")
	void candidateLengthRange() {
		// 떡뽁이: 자모 8, 허용 2. 글자 수는 ceil((8-2)/3)=2 ~ 8+2=10.
		assertThat(TypoCorrector.candidateLengthRange("떡뽁이")).isEqualTo(new TypoCorrector.LengthRange(2, 10));
		// 수박: 자모 5, 허용 1. ceil(4/3)=2 ~ 6
		assertThat(TypoCorrector.candidateLengthRange("수박")).isEqualTo(new TypoCorrector.LengthRange(2, 6));
		// 11글자가 모두 3자모: 자모 33, 허용 2. ceil(31/3)=11 ~ 35
		assertThat(TypoCorrector.candidateLengthRange("값값값값값값값값값값값"))
			.isEqualTo(new TypoCorrector.LengthRange(11, 35));
	}

	@Test
	@DisplayName("ROC-284: 길이 범위 밖 낱말은 허용 거리 밖이다(범위가 너무 좁아 후보를 놓치지 않는다)")
	void lengthRangeNeverExcludesReachableWord() {
		String syllables = "가각간갈값나낙떡볶이뽁수박abc";
		Random random = new Random(284);
		int reachable = 0;
		for (int i = 0; i < 20_000; i++) {
			String query = randomWord(random, syllables, 2, 8);
			String word = mutate(random, syllables, query);
			TypoCorrector.LengthRange range = TypoCorrector.candidateLengthRange(query);
			int allowed = TypoCorrector.allowedDistance(HangulJamo.length(query));
			// 2자 미만 낱말은 후보로 쓰지 않으니 범위에서 빠져도 된다.
			if (SearchText.length(word) >= 2 && HangulJamo.distance(query, word) <= allowed) {
				reachable++;
				assertThat(SearchText.length(word)).as("%s -> %s", query, word).isBetween(range.min(), range.max());
			}
		}
		assertThat(reachable).isGreaterThan(1_000);
	}

	private static String randomWord(Random random, String alphabet, int minLength, int maxLength) {
		int length = minLength + random.nextInt(maxLength - minLength + 1);
		StringBuilder word = new StringBuilder();
		for (int i = 0; i < length; i++) {
			word.append(alphabet.charAt(random.nextInt(alphabet.length())));
		}
		return word.toString();
	}

	/** 글자 하나를 지우거나 넣거나 바꾼다(0~2번). */
	private static String mutate(Random random, String alphabet, String word) {
		StringBuilder result = new StringBuilder(word);
		int edits = random.nextInt(3);
		for (int i = 0; i < edits; i++) {
			int at = random.nextInt(result.length() + 1);
			char ch = alphabet.charAt(random.nextInt(alphabet.length()));
			switch (random.nextInt(3)) {
				case 0 -> result.insert(at, ch);
				case 1 -> {
					if (at < result.length()) {
						result.deleteCharAt(at);
					}
				}
				default -> {
					if (at < result.length()) {
						result.setCharAt(at, ch);
					}
				}
			}
		}
		return result.toString();
	}

}
