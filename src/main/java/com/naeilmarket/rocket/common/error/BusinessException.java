package com.naeilmarket.rocket.common.error;

import java.util.Map;

/**
 * 업무 규칙 위반을 알리는 예외. 서비스 코드에서 던지면 {@link GlobalExceptionHandler}가
 * 공통 오류 형식으로 바꿔 응답한다.
 */
public class BusinessException extends RuntimeException {

	private final ErrorCode errorCode;

	private final Map<String, Object> details;

	public BusinessException(ErrorCode errorCode) {
		this(errorCode, errorCode.message(), Map.of());
	}

	public BusinessException(ErrorCode errorCode, String message, Map<String, Object> details) {
		super(message);
		this.errorCode = errorCode;
		this.details = Map.copyOf(details);
	}

	public ErrorCode getErrorCode() {
		return this.errorCode;
	}

	public Map<String, Object> getDetails() {
		return this.details;
	}

}
