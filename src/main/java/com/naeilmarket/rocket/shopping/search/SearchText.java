package com.naeilmarket.rocket.shopping.search;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 장보기 검색에서 검색어와 상품명·keywords·카테고리 이름을 같은 모양으로 맞추는 규칙(ROC-284): 소문자로 바꾸고 공백 문자를 모두
 * 뺀다. "왕 교자"와 "왕교자"가 같은 값이 된다. {@code %}·{@code _}·{@code \}는 건드리지 않는다(LIKE 이스케이프는 조회 쪽이 한다).
 *
 * <p>
 * DB 쪽 값은 같은 규칙을 SQL로 적용한다({@code lower(regexp_replace(값, WHITESPACE_CLASS, '', 'g'))}). 그래서 공백 문자 집합을 정규식 한
 * 곳({@link #WHITESPACE_CLASS})에 두고 Java와 SQL이 같이 쓴다. 이 집합은 {@code Character.isWhitespace}나
 * {@code Character.isSpaceChar}가 참인 글자와 같다(금지어 매칭의 공백 규칙과 같은 기준, 단위 테스트가 BMP 전체로 확인한다).
 */
public final class SearchText {

	/**
	 * 공백 문자 하나와 맞는 정규식 문자 클래스. Java와 PostgreSQL(ARE) 정규식이 모두 읽는 모양만 쓴다.
	 */
	public static final String WHITESPACE_CLASS = "[\\t\\n\\u000b\\f\\r\\u001c-\\u001f\\u0020\\u00a0\\u1680\\u2000-\\u200a"
			+ "\\u2028\\u2029\\u202f\\u205f\\u3000]";

	private static final Pattern WHITESPACE = Pattern.compile(WHITESPACE_CLASS);

	private SearchText() {
	}

	/** 소문자로 바꾸고 공백 문자를 모두 뺀다. */
	public static String normalize(String value) {
		return WHITESPACE.matcher(value.toLowerCase(Locale.ROOT)).replaceAll("");
	}

	/** 글자 수. 화면 글자 수와 맞추려고 UTF-16 길이가 아니라 코드 포인트로 센다. */
	public static int length(String value) {
		return value.codePointCount(0, value.length());
	}

}
