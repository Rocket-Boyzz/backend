package com.naeilmarket.rocket.common.error;

import org.springframework.http.HttpStatus;

/**
 * 공통 오류 코드. 기능별 코드(예: REQUIRED_FIELD_MISSING, FORBIDDEN_COMPANY)는
 * 백엔드 API 명세서의 각 API 오류 표를 보고 여기에 추가한다.
 */
public enum ErrorCode {

	INVALID_INPUT(HttpStatus.BAD_REQUEST, "입력 값을 확인해 주세요."),
	UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다."),
	FORBIDDEN(HttpStatus.FORBIDDEN, "접근 권한이 없습니다."),
	NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 대상을 찾을 수 없습니다."),
	METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "지원하지 않는 요청 방식입니다."),
	NOT_ACCEPTABLE(HttpStatus.NOT_ACCEPTABLE, "지원하지 않는 응답 형식입니다."),
	CONFLICT(HttpStatus.CONFLICT, "현재 상태와 맞지 않는 요청입니다."),
	UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "지원하지 않는 요청 형식입니다."),
	INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버 내부 오류가 발생했습니다."),

	// 기능별 코드는 공통 코드 뒤에 둔다. fromStatus가 앞에서부터 찾으므로 같은 상태의 공통 코드가 먼저 나와야 한다.

	// 소비자 가입·프로필 (API 명세서 §4)
	PROFILE_REQUIRED(HttpStatus.BAD_REQUEST, "연령대와 성별을 선택해 주세요. 기업 분석에 집계 단위로만 사용합니다."),
	INVALID_PROFILE_VALUE(HttpStatus.BAD_REQUEST, "연령대 또는 성별 값이 올바르지 않습니다."),
	NICKNAME_TAKEN(HttpStatus.CONFLICT, "이미 사용 중인 닉네임입니다."),
	UNSUPPORTED_PROVIDER(HttpStatus.BAD_REQUEST, "지원하지 않는 로그인 제공자입니다.");

	private final HttpStatus status;

	private final String message;

	ErrorCode(HttpStatus status, String message) {
		this.status = status;
		this.message = message;
	}

	public HttpStatus status() {
		return this.status;
	}

	public String message() {
		return this.message;
	}

	/**
	 * 상태 코드에 대응하는 공통 코드. 대응하는 코드가 없으면 {@code null}.
	 */
	public static ErrorCode fromStatus(int status) {
		for (ErrorCode code : values()) {
			if (code.status.value() == status) {
				return code;
			}
		}
		return null;
	}

}
