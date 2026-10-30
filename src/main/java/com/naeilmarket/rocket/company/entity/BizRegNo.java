package com.naeilmarket.rocket.company.entity;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 사업자등록번호 형식 처리. 하이픈은 서버가 빼고 숫자 10자리만 저장한다(company."bizRegNo" CHECK).
 * 마지막 자리는 앞 9자리로 계산한 검증 숫자와 맞아야 한다(ROC-108). 실제로 등록된 번호인지(국세청 진위 확인)는 보지 않는다.
 */
public final class BizRegNo {

	private static final Pattern TEN_DIGITS = Pattern.compile("^[0-9]{10}$");

	/** 앞 9자리에 곱하는 가중치. */
	private static final int[] CHECK_WEIGHTS = { 1, 3, 7, 1, 3, 7, 1, 3, 5 };

	private BizRegNo() {
	}

	/**
	 * 하이픈을 뺀 숫자 10자리. 숫자 10자리가 아니거나 마지막 자리가 검증 숫자와 다르면 빈 값.
	 */
	public static Optional<String> normalize(String input) {
		if (input == null) {
			return Optional.empty();
		}
		String digits = input.replace("-", "");
		if (!TEN_DIGITS.matcher(digits).matches() || checkDigit(digits) != digits.charAt(9) - '0') {
			return Optional.empty();
		}
		return Optional.of(digits);
	}

	// 앞 9자리 × 가중치의 합에 9번째 자리 × 5의 십의 자리를 더하고, 10으로 나눈 나머지를 10에서 뺀다(10이면 0).
	private static int checkDigit(String digits) {
		int sum = 0;
		for (int i = 0; i < CHECK_WEIGHTS.length; i++) {
			sum += (digits.charAt(i) - '0') * CHECK_WEIGHTS[i];
		}
		sum += (digits.charAt(8) - '0') * 5 / 10;
		return (10 - sum % 10) % 10;
	}

	/**
	 * 응답용 마스킹 값(API 명세서 §3 민감값): {@code 1234567891} → {@code 123-45-*****}.
	 */
	public static String mask(String digits) {
		return digits.substring(0, 3) + "-" + digits.substring(3, 5) + "-*****";
	}

}
