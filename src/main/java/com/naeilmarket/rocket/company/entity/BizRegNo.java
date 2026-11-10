package com.naeilmarket.rocket.company.entity;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 사업자등록번호 형식 처리. 하이픈은 서버가 빼고 숫자 10자리만 저장한다(company."bizRegNo" CHECK).
 * 요구사항 FR-002대로 형식(숫자 10자리)과 중복만 본다. 마지막 자리 검증 숫자는 보지 않는다(ROC-246, ROC-108에서 넣었던 검사를 뺐다).
 * 실제로 등록된 번호인지는 국세청 진위 확인(FR-004, Should)에서 보기로 했다.
 */
public final class BizRegNo {

	private static final Pattern TEN_DIGITS = Pattern.compile("^[0-9]{10}$");

	private BizRegNo() {
	}

	/**
	 * 하이픈을 뺀 숫자 10자리. 숫자 10자리가 아니면 빈 값.
	 */
	public static Optional<String> normalize(String input) {
		if (input == null) {
			return Optional.empty();
		}
		String digits = input.replace("-", "");
		if (!TEN_DIGITS.matcher(digits).matches()) {
			return Optional.empty();
		}
		return Optional.of(digits);
	}

	/**
	 * 응답용 마스킹 값(API 명세서 §3 민감값): {@code 1234567891} → {@code 123-45-*****}.
	 */
	public static String mask(String digits) {
		return digits.substring(0, 3) + "-" + digits.substring(3, 5) + "-*****";
	}

}
