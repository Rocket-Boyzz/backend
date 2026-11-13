package com.naeilmarket.rocket.shopping.search;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 검색어와 가장 가까운 아는 낱말을 골라 오타를 고친다(ROC-284). 상태가 없고 DB를 읽지 않는다. 낱말 목록은 호출하는 쪽이 넘긴다.
 *
 * <p>
 * 규칙:
 * <ul>
 * <li>거리는 {@link HangulJamo#distance}(자모 단위 Levenshtein)다.</li>
 * <li>허용 거리: 검색어 자모 수가 {@value #SHORT_QUERY_MAX_JAMO} 이하면 {@value #SHORT_MAX_DISTANCE}, 그보다 길면
 * {@value #LONG_MAX_DISTANCE}.</li>
 * <li>검색어가 {@value #MIN_QUERY_LENGTH}자 미만이면 고치지 않는다. 낱말이 {@value #MIN_QUERY_LENGTH}자 미만인 후보도 쓰지
 * 않는다.</li>
 * <li>검색어와 같은 낱말(거리 0)이 있으면 이미 아는 낱말이라 고치지 않는다.</li>
 * <li>후보는 가까운 순서로 최대 {@value #MAX_CANDIDATES}개다. 순서는 거리가 가까운 것, 같으면 동의어·카테고리 낱말(우선 낱말), 그다음 글자 수
 * 차이가 작은 것, 마지막으로 사전순이다. 입력 순서에 상관없이 결과가 같다.</li>
 * </ul>
 */
public final class TypoCorrector {

	/** 이보다 짧은 검색어는 고치지 않는다. */
	public static final int MIN_QUERY_LENGTH = 2;

	/** 한 번에 내는 교정 후보의 최대 개수. */
	public static final int MAX_CANDIDATES = 3;

	static final int SHORT_QUERY_MAX_JAMO = 6;

	static final int SHORT_MAX_DISTANCE = 1;

	static final int LONG_MAX_DISTANCE = 2;

	/** 한 글자가 낼 수 있는 자모 수의 최댓값(초성·중성·종성). */
	private static final int MAX_JAMO_PER_CHARACTER = 3;

	private static final int PRIORITY_WORD = 0;

	private static final int OTHER_WORD = 1;

	private static final Comparator<Candidate> BEST_FIRST = Comparator.comparingInt(Candidate::distance)
		.thenComparingInt(Candidate::priority)
		.thenComparingInt(Candidate::lengthDifference)
		.thenComparing(Candidate::word);

	private TypoCorrector() {
	}

	/** 자모 수에 따른 허용 거리. */
	public static int allowedDistance(int jamoCount) {
		return (jamoCount <= SHORT_QUERY_MAX_JAMO) ? SHORT_MAX_DISTANCE : LONG_MAX_DISTANCE;
	}

	/**
	 * 허용 거리 안에 들 수 있는 후보 낱말의 글자 수 범위. DB에서 후보를 읽을 때 길이로 좁히는 데 쓴다. 낱말 하나의 자모 수는 글자 수의
	 * 1~3배이고 자모 수가 허용 거리보다 더 벌어지면 거리가 허용을 넘으므로, 글자 수는 {@code ceil((검색어 자모 수 - 허용 거리) / 3)}
	 * (단 2 이상)부터 {@code 검색어 자모 수 + 허용 거리}까지다.
	 */
	public static LengthRange candidateLengthRange(String query) {
		int jamoCount = HangulJamo.length(query);
		int allowed = allowedDistance(jamoCount);
		int min = Math.max(MIN_QUERY_LENGTH, Math.ceilDiv(Math.max(jamoCount - allowed, 0), MAX_JAMO_PER_CHARACTER));
		return new LengthRange(min, jamoCount + allowed);
	}

	/**
	 * 가장 가까운 아는 낱말들을 가까운 순서로 최대 {@value #MAX_CANDIDATES}개 낸다. 호출하는 쪽이 앞에서부터 하나씩 써 보고 처음으로
	 * 결과가 나온 것을 쓴다.
	 * @param query 정규화한 검색어
	 * @param priorityWords 동의어·카테고리 낱말(같은 거리면 먼저 고른다)
	 * @param otherWords 상품명 낱말
	 * @return 고칠 낱말 후보. 고치지 않을 때(2자 미만, 이미 아는 낱말, 허용 거리 안에 후보 없음) 빈 목록
	 */
	public static List<String> candidates(String query, Collection<String> priorityWords,
			Collection<String> otherWords) {
		int queryLength = SearchText.length(query);
		if (queryLength < MIN_QUERY_LENGTH) {
			return List.of();
		}
		int allowed = allowedDistance(HangulJamo.length(query));
		// 같은 낱말이 양쪽에 있으면 우선 쪽으로 센다.
		Map<String, Integer> priorityByWord = new HashMap<>();
		otherWords.forEach((word) -> priorityByWord.put(word, OTHER_WORD));
		priorityWords.forEach((word) -> priorityByWord.put(word, PRIORITY_WORD));

		List<Candidate> found = new ArrayList<>();
		for (Map.Entry<String, Integer> entry : priorityByWord.entrySet()) {
			String word = entry.getKey();
			int wordLength = SearchText.length(word);
			if (wordLength < MIN_QUERY_LENGTH) {
				continue;
			}
			int distance = HangulJamo.distance(query, word);
			if (distance == 0) {
				return List.of();
			}
			if (distance > allowed) {
				continue;
			}
			found.add(new Candidate(word, distance, entry.getValue(), Math.abs(wordLength - queryLength)));
		}
		return found.stream().sorted(BEST_FIRST).limit(MAX_CANDIDATES).map(Candidate::word).toList();
	}

	/** 후보 낱말의 글자 수(코드 포인트) 범위. 양 끝을 포함한다. */
	public record LengthRange(int min, int max) {
	}

	private record Candidate(String word, int distance, int priority, int lengthDifference) {
	}

}
