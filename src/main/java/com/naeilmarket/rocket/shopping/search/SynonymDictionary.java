package com.naeilmarket.rocket.shopping.search;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 검색 동의어 사전(ROC-284). 앱 시작 때 한 번 읽고 바꾸지 않는다(불변이라 여러 요청이 함께 쓴다).
 *
 * <p>
 * 파일 형식: 한 줄이 한 묶음, 쉼표로 낱말을 나눈다. {@code #}으로 시작하는 줄은 주석, 빈 줄은 무시한다. 낱말은 검색어와 같은 모양(소문자,
 * 공백 없음, {@link SearchText#normalize})으로 읽는다. 묶음은 낱말 2개 이상이어야 하고 낱말은 2자 이상이어야 한다(1글자 낱말이
 * 대량 일치를 만드는 것을 막는다).
 *
 * <p>
 * 변형: 정규화한 검색어에 사전 낱말이 들어 있으면 그 부분을 같은 묶음의 다른 낱말로 바꾼 문자열을 만든다. 한 번에 한 곳만 바꾸고(두 군데를
 * 한꺼번에 바꾸지 않는다), 긴 낱말부터, 같은 길이면 사전순으로, 한 낱말은 나온 자리 순으로 바꾼다. 변형은 원래 검색어를 포함해
 * {@link #MAX_VARIANTS}개까지라 SQL이 커지지 않고, 어느 변형이 잘리는지도 항상 같다.
 */
public final class SynonymDictionary {

	/** 원래 검색어를 포함한 변형의 최대 개수. */
	public static final int MAX_VARIANTS = 30;

	private static final int MIN_WORD_LENGTH = 2;

	private static final String COMMENT_PREFIX = "#";

	private static final char BYTE_ORDER_MARK = '\uFEFF';

	private static final String WORD_SEPARATOR = ",";

	private final List<List<String>> groups;

	private final Set<String> words;

	/** 낱말 -> 같은 묶음(여러 개면 모두)의 다른 낱말. 묶음 순서로 중복 없이. */
	private final Map<String, List<String>> alternatives;

	/** 긴 낱말부터, 같은 길이면 사전순. */
	private final List<String> wordsLongestFirst;

	private SynonymDictionary(List<List<String>> groups) {
		this.groups = groups;
		Map<String, Set<String>> byWord = new LinkedHashMap<>();
		for (List<String> group : groups) {
			for (String word : group) {
				Set<String> others = byWord.computeIfAbsent(word, (key) -> new LinkedHashSet<>());
				for (String other : group) {
					if (!other.equals(word)) {
						others.add(other);
					}
				}
			}
		}
		Map<String, List<String>> frozen = new LinkedHashMap<>();
		byWord.forEach((word, others) -> frozen.put(word, List.copyOf(others)));
		this.alternatives = Collections.unmodifiableMap(frozen);
		this.words = Collections.unmodifiableSet(new LinkedHashSet<>(byWord.keySet()));
		List<String> ordered = new ArrayList<>(byWord.keySet());
		ordered.sort(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()));
		this.wordsLongestFirst = List.copyOf(ordered);
	}

	/**
	 * 파일의 줄로 사전을 만든다.
	 * @throws IllegalArgumentException 낱말이 둘 미만인 묶음이나 2자 미만 낱말이 있을 때(기동을 막아 잘못된 사전으로 검색하지 않게 한다)
	 */
	public static SynonymDictionary fromLines(List<String> lines) {
		List<List<String>> groups = new ArrayList<>();
		for (int index = 0; index < lines.size(); index++) {
			String line = lines.get(index);
			if (index == 0 && !line.isEmpty() && line.charAt(0) == BYTE_ORDER_MARK) {
				line = line.substring(1);
			}
			String stripped = line.strip();
			if (stripped.isEmpty() || stripped.startsWith(COMMENT_PREFIX)) {
				continue;
			}
			Set<String> group = new LinkedHashSet<>();
			for (String cell : stripped.split(WORD_SEPARATOR)) {
				String word = SearchText.normalize(cell);
				if (word.isEmpty()) {
					continue;
				}
				if (SearchText.length(word) < MIN_WORD_LENGTH) {
					throw new IllegalArgumentException(
							"synonym word must have at least " + MIN_WORD_LENGTH + " characters: line " + (index + 1));
				}
				group.add(word);
			}
			if (group.size() < 2) {
				throw new IllegalArgumentException(
						"synonym group must have at least 2 distinct words: line " + (index + 1));
			}
			groups.add(List.copyOf(group));
		}
		return new SynonymDictionary(List.copyOf(groups));
	}

	/** 읽은 묶음(파일 순서). */
	public List<List<String>> groups() {
		return this.groups;
	}

	/** 사전의 모든 낱말(정규화한 모양). */
	public Set<String> words() {
		return this.words;
	}

	/**
	 * 정규화한 검색어와 그 동의어 변형. 원래 검색어가 항상 첫째이고, 중복은 없고, 최대 {@link #MAX_VARIANTS}개다.
	 * @param normalizedQuery {@link SearchText#normalize}를 거친 검색어
	 */
	public List<String> expand(String normalizedQuery) {
		Set<String> variants = new LinkedHashSet<>();
		variants.add(normalizedQuery);
		for (String word : this.wordsLongestFirst) {
			List<String> others = this.alternatives.get(word);
			for (int at = normalizedQuery.indexOf(word); at >= 0; at = normalizedQuery.indexOf(word, at + 1)) {
				for (String other : others) {
					if (variants.size() >= MAX_VARIANTS) {
						return List.copyOf(variants);
					}
					variants.add(normalizedQuery.substring(0, at) + other
							+ normalizedQuery.substring(at + word.length()));
				}
			}
		}
		return List.copyOf(variants);
	}

}
