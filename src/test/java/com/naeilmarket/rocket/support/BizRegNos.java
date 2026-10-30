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
	 * 앞 9자리는 무작위, 마지막 자리는 검증 숫자로 맞춘 숫자 10자리(ROC-108). 구현과 따로 계산해 테스트의 기준으로 쓴다.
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

	/** {@code 1234567891} → {@code 123-45-67891} */
	public static String hyphenated(String digits) {
		return digits.substring(0, 3) + "-" + digits.substring(3, 5) + "-" + digits.substring(5);
	}

}
