package com.naeilmarket.rocket.ai.client;

import java.util.Map;

/**
 * 실패({@link AiJobStatus#FAILED})한 AI 작업의 {@code error}. 작업 조회 응답에 담겨 오며 HTTP 오류가 아니다.
 *
 * @param code AI 서버의 오류 code(예: INSIGHT_VALIDATION_FAILED)
 * @param message AI 서버의 오류 메시지
 * @param details 세부 정보(attempts·traceId 등). 없으면 빈 맵
 */
public record AiJobError(String code, String message, Map<String, Object> details) {

}
