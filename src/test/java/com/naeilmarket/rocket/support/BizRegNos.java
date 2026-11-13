package com.naeilmarket.rocket.support;

import java.util.concurrent.ThreadLocalRandom;

/**
 * 테스트용 사업자등록번호. 테스트끼리 같은 DB를 쓰므로 매번 새로 만든다.
 */
public final class BizRegNos {

	private static final int[] CHECK_WEIGHTS = { 1, 3, 7, 1, 3, 7, 1, 3, 5 };

	private BizRegNos() {
	}

	/**
	 * 앞 9자리는 무작위, 마지막 자리는 검증 숫자로 맞춘 숫자 10자리. 서버는 검증 숫자를 보지 않지만(ROC-246) 실제 번호와 같은 모양을
	 * 쓰려고 맞춘다.
	 */
	public static String unique() {
		String prefix = String.valueOf(ThreadLocalRandom.current().nextLong(100_000_000L, 1_000_000_000L));
		int sum = 0;
		for (int i = 0; i < CHECK_WEIGHTS.length; i++) {
			sum += (prefix.charAt(i) - '0') * CHECK_WEIGHTS[i];
		}
		sum += (prefix.charAt(8) - '0') * 5 / 10;
		return prefix + (10 - sum % 10) % 10;
	}

	/**
	 * {@link #unique()}의 마지막 자리만 바꿔 검증 숫자와 일부러 다르게 만든 숫자 10자리. 서버는 검증 숫자를 보지 않으므로(ROC-246) 받아야 한다.
	 */
	public static String uniqueWithWrongCheckDigit() {
		String valid = unique();
		int last = valid.charAt(9) - '0';
		return valid.substring(0, 9) + (last + 1) % 10;
	}

	/** {@code 1234567891} → {@code 123-45-67891} */
	public static String hyphenated(String digits) {
		return digits.substring(0, 3) + "-" + digits.substring(3, 5) + "-" + digits.substring(5);
	}

}
