package com.naeilmarket.rocket.shopping.search;

/**
 * 한글 음절을 초성·중성·종성 자모로 풀어 편집 거리(Levenshtein)를 구한다(오타 교정용, ROC-284). "떡뽁이"와 "떡볶이"는 글자 하나가
 * 다르지만 자모로는 ㅃ/ㅂ, ㄱ/ㄲ 두 개만 다르다.
 *
 * <p>
 * 풀어 낸 자모는 호환 자모(ㄱ, ㅏ …)로 표시한다. 사용자가 낱자로 친 자모(ㅂ)도 같은 글자라 같게 센다. 종성이 없는 음절은 자모를 둘만
 * 내고, 겹받침(ㄳ)·겹모음(ㅘ)은 자모 하나로 센다. 한글 음절이 아닌 글자는 풀지 않고 한 단위로 센다.
 */
public final class HangulJamo {

	private static final int SYLLABLE_FIRST = 0xAC00;

	private static final int SYLLABLE_LAST = 0xD7A3;

	private static final int VOWEL_COUNT = 21;

	private static final int FINAL_COUNT = 28;

	private static final String INITIALS = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ";

	private static final String VOWELS = "ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅘㅙㅚㅛㅜㅝㅞㅟㅠㅡㅢㅣ";

	/** 종성 없음(0)을 빼고 27개. */
	private static final String FINALS = "ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ";

	private HangulJamo() {
	}

	/** 음절을 자모로 풀고 나머지 글자는 그대로 둔 문자열. */
	public static String decompose(String value) {
		StringBuilder jamo = new StringBuilder(value.length() * 3);
		value.codePoints().forEach((codePoint) -> {
			if (codePoint >= SYLLABLE_FIRST && codePoint <= SYLLABLE_LAST) {
				int offset = codePoint - SYLLABLE_FIRST;
				int initial = offset / (VOWEL_COUNT * FINAL_COUNT);
				int vowel = (offset % (VOWEL_COUNT * FINAL_COUNT)) / FINAL_COUNT;
				int last = offset % FINAL_COUNT;
				jamo.append(INITIALS.charAt(initial)).append(VOWELS.charAt(vowel));
				if (last > 0) {
					jamo.append(FINALS.charAt(last - 1));
				}
			}
			else {
				jamo.appendCodePoint(codePoint);
			}
		});
		return jamo.toString();
	}

	/** 자모로 푼 뒤의 단위 수. */
	public static int length(String value) {
		String jamo = decompose(value);
		return jamo.codePointCount(0, jamo.length());
	}

	/** 자모 단위 Levenshtein 거리. 삽입·삭제·치환을 각각 1로 센다. */
	public static int distance(String left, String right) {
		int[] a = decompose(left).codePoints().toArray();
		int[] b = decompose(right).codePoints().toArray();
		int[] previous = new int[b.length + 1];
		int[] current = new int[b.length + 1];
		for (int j = 0; j <= b.length; j++) {
			previous[j] = j;
		}
		for (int i = 1; i <= a.length; i++) {
			current[0] = i;
			for (int j = 1; j <= b.length; j++) {
				int substitution = previous[j - 1] + ((a[i - 1] == b[j - 1]) ? 0 : 1);
				current[j] = Math.min(substitution, Math.min(previous[j] + 1, current[j - 1] + 1));
			}
			int[] swap = previous;
			previous = current;
			current = swap;
		}
		return previous[b.length];
	}

}
