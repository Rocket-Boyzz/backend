package com.naeilmarket.rocket.company.entity;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 사업자등록번호 형식 처리. 하이픈은 서버가 빼고 숫자 10자리만 저장한다(company."bizRegNo" CHECK).
 * 검증 숫자 계산은 ROC-108(사업자번호 형식·중복 검사)에서 다룬다.
 */
public final class BizRegNo {

	private static final Pattern TEN_DIGITS = Pattern.compile("^[0-9]{10}$");

	private BizRegNo() {
	}

	/**
	 * 하이픈을 뺀 숫자 10자리. 형식이 맞지 않으면 빈 값.
	 */
	public static Optional<String> normalize(String input) {
		if (input == null) {
			return Optional.empty();
		}
		String digits = input.replace("-", "");
		return TEN_DIGITS.matcher(digits).matches() ? Optional.of(digits) : Optional.empty();
	}

	/**
	 * 응답용 마스킹 값(API 명세서 §3 민감값): {@code 1234567891} → {@code 123-45-*****}.
	 */
	public static String mask(String digits) {
		return digits.substring(0, 3) + "-" + digits.substring(3, 5) + "-*****";
	}

}
