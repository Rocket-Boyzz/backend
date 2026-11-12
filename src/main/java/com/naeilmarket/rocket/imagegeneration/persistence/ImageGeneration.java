package com.naeilmarket.rocket.imagegeneration.persistence;

import java.time.Instant;
import java.util.UUID;

/**
 * 대표 이미지 생성 기록 한 행({@code "productImageGeneration"}, ROC-303). 요청 사실(횟수·입력 지문)과 저장된 파일 연결만 담고 AI가 만든 글·판정은
 * 담지 않는다.
 *
 * @param groupId 생성 그룹(상품 페이지 작성 한 번). 횟수를 세는 단위
 * @param inputHash 입력 지문(SHA-256 hex)
 * @param aiJobId AI 작업 ID
 * @param productImageId 생성된 이미지. 완료 전이거나 이미지를 정리했으면 {@code null}
 * @param completedAt 완료한 시각. 완료하지 않았으면 {@code null}
 */
public record ImageGeneration(UUID id, UUID companyId, UUID groupId, String inputHash, String aiJobId,
		ImageGenerationStatus status, UUID productImageId, Instant createdAt, Instant completedAt) {

}
