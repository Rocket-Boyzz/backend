package com.naeilmarket.rocket.imagegeneration.dto;

import com.naeilmarket.rocket.ai.client.AiJobStatus;

/**
 * 대표 이미지 생성 접수 응답(202). 설명 초안 접수 응답과 같은 모양에 몇 번째 시도인지와 남은 재시도 횟수를 더했다. 화면은 {@code statusUrl}로 작업
 * 조회({@code GET /ai-jobs/{jobId}})를 부른다.
 * @param jobId AI 서버가 만든 작업 ID
 * @param type 늘 {@code image_draft}
 * @param status 접수 직후 상태(AI가 준 값, 보통 {@code CREATED})
 * @param statusUrl 작업 조회 경로({@code /api/v1/ai-jobs/{jobId}})
 * @param attemptNo 이 그룹에서 횟수에 넣는 몇 번째 시도인지(1~3)
 * @param remainingRetries 남은 다시 만들기 횟수(최대 3회 − attemptNo)
 */
public record ImageGenerationAcceptedResponse(String jobId, String type, AiJobStatus status, String statusUrl,
		int attemptNo, int remainingRetries) {

}
