package com.naeilmarket.rocket.common.error;

import java.util.Map;

/**
 * 백엔드 API 명세서 「공통 오류 형식」.
 * <pre>
 * { "error": { "code": "...", "message": "...", "requestId": "req_...", "details": { } } }
 * </pre>
 */
public record ErrorResponse(Body error) {

	public static ErrorResponse of(String code, String message, String requestId, Map<String, Object> details) {
		return new ErrorResponse(new Body(code, message, requestId, details));
	}

	public record Body(String code, String message, String requestId, Map<String, Object> details) {
	}

}
