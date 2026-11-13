package com.naeilmarket.rocket.common.error;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatusCode;

/**
 * 다른 서버(현재는 AI 서버)가 공통 오류 형식으로 돌려준 오류를 그 상태·code·message·details 그대로 브라우저에 전달하는 예외
 * (공통 ADR-011 "AI 오류는 같은 code로 전달"). {@link GlobalExceptionHandler}가 공통 오류 응답으로 바꾼다.
 *
 * <p>{@link BusinessException}은 backend가 정한 {@link ErrorCode}만 실을 수 있어, 상대 서버가 정하는 code(예:
 * {@code JOB_NOT_FOUND}, {@code AI_BUDGET_EXCEEDED})를 그대로 실을 때만 이 예외를 쓴다. 기존 {@link BusinessException}
 * 사용처에는 영향이 없다.
 */
public class ForwardedErrorException extends RuntimeException {

	/** 상대 서버가 보낸 code를 응답·로그에 그대로 쓰기 전에 거르는 식별자 모양. 이 모양이 아니면 전달하지 않는다. */
	private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");

	private final HttpStatusCode status;

	private final String code;

	private final Map<String, Object> details;

	/**
	 * @param status 전달할 HTTP 상태. 4xx·5xx만 받는다
	 * @param code 상대 서버의 오류 code. {@link #isValidCode(String)}를 지켜야 한다
	 * @param message 상대 서버의 오류 메시지
	 * @param details 상대 서버의 오류 세부 정보. 없으면 빈 맵
	 * @throws IllegalArgumentException 상태가 4xx·5xx가 아니거나 code가 식별자 모양이 아닐 때
	 */
	public ForwardedErrorException(HttpStatusCode status, String code, String message, Map<String, Object> details) {
		super(message);
		if (!status.is4xxClientError() && !status.is5xxServerError()) {
			throw new IllegalArgumentException("forwarded status must be 4xx or 5xx");
		}
		if (!isValidCode(code)) {
			throw new IllegalArgumentException("forwarded error code must match " + CODE.pattern());
		}
		this.status = status;
		this.code = code;
		// 상대 서버의 JSON에는 null 값이 들어 있을 수 있어 Map.copyOf(null 값 거부)를 쓰지 않는다.
		this.details = (details != null) ? Collections.unmodifiableMap(new LinkedHashMap<>(details)) : Map.of();
	}

	/**
	 * 영문 대문자로 시작하고 대문자·숫자·밑줄만 쓴 64자 이하 식별자인지. 상대 서버가 보낸 값이 로그·응답에 임의 문자열로
	 * 들어가지 못하게 한다.
	 */
	public static boolean isValidCode(String code) {
		return code != null && CODE.matcher(code).matches();
	}

	public HttpStatusCode getStatus() {
		return this.status;
	}

	public String getCode() {
		return this.code;
	}

	public Map<String, Object> getDetails() {
		return this.details;
	}

}
