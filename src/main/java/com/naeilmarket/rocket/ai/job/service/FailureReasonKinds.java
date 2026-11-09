package com.naeilmarket.rocket.ai.job.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.naeilmarket.rocket.ai.client.AiJobError;

/**
 * 실패한 AI 작업의 {@code details.failedAttempts}에서 "사유 종류"만 뽑아 내부 로그용 한 줄로 만든다(ROC-213).
 *
 * <p>
 * AI가 주는 사유는 {@code 검사이름: 설명} 또는 {@code llm: 예외 종류} 모양이고, 설명 부분에 LLM 응답 속 항목 이름·값이 들어갈 수 있다(AI 입력 명세
 * 8절). 그래서 첫 ':' 앞의 종류 토큰만 남기고, {@code llm}일 때만 뒤의 예외 종류 이름(영문자로 시작하는 식별자)을 덧붙인다. 한글 문장·숫자·줄바꿈 등 토큰이 아닌 값은
 * {@value #OTHER}로 바꿔, 줄바꿈으로 로그 줄을 꾸밀 수도 없다.
 *
 * <p>
 * 모양: {@code 1:schema+banned,2:llm:Timeout}. 시도 번호는 AI가 준 값이 아니라 목록 순서(1부터)다. 시도·사유 개수와 전체 길이({@value #MAX_LENGTH}자)를
 * 제한하고, 넘치면 {@code ...}로 끝낸다. 사유를 하나도 못 뽑으면 {@value #NONE}이다.
 */
final class FailureReasonKinds {

	static final int MAX_LENGTH = 200;

	static final String NONE = "none";

	static final String OTHER = "other";

	private static final String TRUNCATED = "...";

	private static final int MAX_ATTEMPTS = 5;

	private static final int MAX_REASONS_PER_ATTEMPT = 5;

	private static final String LLM = "llm";

	/** 검사 이름·종류 토큰. 영문자로 시작하는 짧은 식별자다. */
	private static final Pattern KIND = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{0,31}");

	/** llm 사유 뒤에 남길 예외 종류 이름(패키지를 포함한 클래스 이름 포함). 영문자로 시작해야 해서 상태 코드 같은 숫자(429)는 남지 않는다. */
	private static final Pattern EXCEPTION_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_.]{0,63}");

	private FailureReasonKinds() {
	}

	/**
	 * @param error AI 오류. {@code null}이거나 {@code failedAttempts}가 없거나 모양이 다르면 {@value #NONE}
	 */
	static String of(AiJobError error) {
		if (error == null || error.details() == null
				|| !(error.details().get("failedAttempts") instanceof List<?> attempts)) {
			return NONE;
		}
		StringBuilder out = new StringBuilder();
		boolean truncated = false;
		int limit = Math.min(attempts.size(), MAX_ATTEMPTS);
		for (int position = 0; position < limit && !truncated; position++) {
			List<String> kinds = kindsOf(attempts.get(position));
			for (int i = 0; i < kinds.size() && !truncated; i++) {
				String separator = (i > 0) ? "+" : (((out.length() > 0) ? "," : "") + (position + 1) + ":");
				String piece = separator + kinds.get(i);
				if (out.length() + piece.length() > MAX_LENGTH - TRUNCATED.length()) {
					truncated = true;
				}
				else {
					out.append(piece);
				}
			}
		}
		if (out.length() == 0) {
			return NONE;
		}
		return truncated ? out.append(TRUNCATED).toString() : out.toString();
	}

	private static List<String> kindsOf(Object attempt) {
		List<String> kinds = new ArrayList<>();
		if (!(attempt instanceof Map<?, ?> map) || !(map.get("reasons") instanceof List<?> reasons)) {
			return kinds;
		}
		for (Object reason : reasons) {
			if (reason instanceof String text) {
				kinds.add(kindOf(text));
				if (kinds.size() == MAX_REASONS_PER_ATTEMPT) {
					break;
				}
			}
		}
		return kinds;
	}

	private static String kindOf(String reason) {
		int colon = reason.indexOf(':');
		if (colon < 0) {
			return OTHER;
		}
		String kind = reason.substring(0, colon).strip();
		if (!KIND.matcher(kind).matches()) {
			return OTHER;
		}
		if (LLM.equals(kind)) {
			String exception = reason.substring(colon + 1).strip();
			if (EXCEPTION_NAME.matcher(exception).matches()) {
				return LLM + ":" + exception;
			}
		}
		return kind;
	}

}
