package com.naeilmarket.rocket.contentcheck.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.naeilmarket.rocket.contentcheck.dto.ContentHit;

/**
 * 금지어 목록으로 문구에서 걸린 표현과 위치를 찾는다(ADR 2026-10-29-content-check). 상태가 없어 여러 요청이 함께 쓴다.
 *
 * <p>
 * 매칭 규칙:
 * <ul>
 * <li>대소문자를 가리지 않는다.</li>
 * <li>문자열 안의 공백 문자(공백·탭·줄바꿈 등 유니코드 공백)를 무시하고 부분 일치로 찾는다. "신 라 면"도 "신라면"에 걸린다.</li>
 * <li>단, 원문에서 공백을 하나라도 건너뛴 일치는 그 구간의 시작이 토큰(공백으로 나뉜 덩어리)의 시작이고 끝이 토큰의 끝일 때만 인정한다.
 * "신 라 면 맛"의 "신 라 면"은 걸리고, "청정 원료"(청정원)·"구워진 라면"(진라면)은 걸리지 않는다. 공백 없이 붙은 일치는 부분 일치
 * 그대로다.</li>
 * <li>위치(start·end)는 원문 문자열 기준 UTF-16 인덱스이고, text는 원문에서 그 범위를 잘라 낸 부분이다.</li>
 * <li>영문·숫자로만 된 3자 이하 짧은 금지어(예: CJ)는 원문에서 바로 앞뒤 글자가 영문·숫자가 아닐 때만 걸린다(오탐 방지).</li>
 * <li>같은 위치의 중복 hit는 하나만 남기고, start·end 순으로 정렬한다.</li>
 * </ul>
 */
public final class BannedTermMatcher {

	// 이 길이 이하의 영문·숫자 금지어는 단어 경계에서만 건다. "CJ"가 "CJK"·"ABCJ"에 걸리지 않게 한다.
	static final int SHORT_TERM_MAX_LENGTH = 3;

	private static final String COMMENT_PREFIX = "#";

	private static final char BYTE_ORDER_MARK = '﻿';

	private final List<String> terms;

	private BannedTermMatcher(List<String> terms) {
		this.terms = terms;
	}

	/**
	 * 목록 파일의 줄로 만든다. 한 줄에 금지어 하나, {@code #}으로 시작하는 줄은 주석, 빈 줄은 무시한다. 공백을 뺀 소문자 기준으로 같은
	 * 금지어는 하나만 남긴다.
	 */
	public static BannedTermMatcher fromLines(List<String> lines) {
		Set<String> normalized = new LinkedHashSet<>();
		boolean first = true;
		for (String line : lines) {
			String value = line;
			if (first && !value.isEmpty() && value.charAt(0) == BYTE_ORDER_MARK) {
				value = value.substring(1);
			}
			first = false;
			String stripped = value.strip();
			if (stripped.isEmpty() || stripped.startsWith(COMMENT_PREFIX)) {
				continue;
			}
			String term = normalize(stripped);
			if (!term.isEmpty()) {
				normalized.add(term);
			}
		}
		return new BannedTermMatcher(List.copyOf(normalized));
	}

	public boolean isEmpty() {
		return this.terms.isEmpty();
	}

	/** 공백을 빼고 소문자로 바꾼 금지어(목록 순서). */
	public List<String> terms() {
		return this.terms;
	}

	/**
	 * {@code text}에서 걸린 표현을 찾는다.
	 * @param field hit에 적을 필드 이름
	 * @param text 검사할 원문. {@code null}이면 hit 없음
	 * @return start·end 순으로 정렬한, 같은 위치가 겹치지 않는 hit 목록
	 */
	public List<ContentHit> find(String field, String text) {
		if (text == null || text.isEmpty() || this.terms.isEmpty()) {
			return List.of();
		}
		// 공백을 뺀 소문자 문자열과, 그 각 글자의 원문 위치. 원문 위치로 되돌려 start·end·text를 만든다.
		StringBuilder compact = new StringBuilder(text.length());
		int[] originalIndex = new int[text.length()];
		for (int i = 0; i < text.length(); i++) {
			char ch = text.charAt(i);
			if (isIgnorable(ch)) {
				continue;
			}
			originalIndex[compact.length()] = i;
			compact.append(Character.toLowerCase(ch));
		}
		String haystack = compact.toString();

		Set<Span> spans = new LinkedHashSet<>();
		for (String term : this.terms) {
			boolean needsBoundary = isShortAlphanumeric(term);
			for (int at = haystack.indexOf(term); at >= 0; at = haystack.indexOf(term, at + 1)) {
				int start = originalIndex[at];
				int end = originalIndex[at + term.length() - 1] + 1;
				if (needsBoundary && !isWordBoundary(text, start, end)) {
					continue;
				}
				// 공백을 건너뛴 일치는 원문 토큰을 통째로 덮을 때만 인정한다. "청정 원료"의 "청정 원"처럼 띄어 쓴 다른 낱말에
				// 걸치는 오탐을 막는다.
				if (end - start > term.length() && !coversWholeTokens(text, start, end)) {
					continue;
				}
				spans.add(new Span(start, end));
			}
		}
		List<ContentHit> hits = new ArrayList<>(spans.size());
		spans.stream()
			.sorted(Comparator.comparingInt(Span::start).thenComparingInt(Span::end))
			.forEach((span) -> hits.add(new ContentHit(text.substring(span.start(), span.end()), field,
					span.start(), span.end())));
		return List.copyOf(hits);
	}

	/** 금지어·원문을 같은 기준으로 맞춘다: 공백 문자를 빼고 글자마다 소문자로. 글자 수가 바뀌지 않아 위치를 되돌릴 수 있다. */
	static String normalize(String value) {
		StringBuilder builder = new StringBuilder(value.length());
		for (int i = 0; i < value.length(); i++) {
			char ch = value.charAt(i);
			if (!isIgnorable(ch)) {
				builder.append(Character.toLowerCase(ch));
			}
		}
		return builder.toString();
	}

	// 공백·탭·줄바꿈과 유니코드 공백(전각 공백 U+3000, NBSP 등)
	private static boolean isIgnorable(char ch) {
		return Character.isWhitespace(ch) || Character.isSpaceChar(ch);
	}

	private static boolean isShortAlphanumeric(String term) {
		if (term.length() > SHORT_TERM_MAX_LENGTH) {
			return false;
		}
		for (int i = 0; i < term.length(); i++) {
			if (!isAsciiAlphanumeric(term.charAt(i))) {
				return false;
			}
		}
		return true;
	}

	private static boolean isWordBoundary(String text, int start, int end) {
		boolean before = start == 0 || !isAsciiAlphanumeric(text.charAt(start - 1));
		boolean after = end == text.length() || !isAsciiAlphanumeric(text.charAt(end));
		return before && after;
	}

	/** 구간의 시작이 토큰(공백으로 나뉜 덩어리)의 시작이고 끝이 토큰의 끝인지. */
	private static boolean coversWholeTokens(String text, int start, int end) {
		boolean startsToken = start == 0 || isIgnorable(text.charAt(start - 1));
		boolean endsToken = end == text.length() || isIgnorable(text.charAt(end));
		return startsToken && endsToken;
	}

	private static boolean isAsciiAlphanumeric(char ch) {
		return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9');
	}

	private record Span(int start, int end) {
	}

}
