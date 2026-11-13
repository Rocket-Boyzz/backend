package com.naeilmarket.rocket.imagegeneration.dto;

import java.util.List;

import tools.jackson.databind.JsonNode;

/**
 * 대표 이미지 생성 요청(ai ADR 2026-11-12 대표 이미지 생성 §3 {@code POST /product-image-generations}). 검증 전이라 모두 비어 있을 수 있다.
 * 설명 초안 요청({@code IntroDraftRequest})과 같은 이유로 {@code categoryId}는 JSON 값 그대로 받는다(숫자 필드로 받으면 Jackson이 소수를 잘라
 * 정수로 바꾸거나 형식 오류를 필수값 검사보다 먼저 응답한다). {@code generationGroupId}도 문자열이 아닌 값(숫자 등)을 서비스가 400
 * {@code INVALID_INPUT}으로 거절하도록 JSON 값 그대로 받는다.
 *
 * @param generationGroupId 생성 그룹. 상품 페이지 작성 한 번을 묶는 uuid로 프론트가 만든다
 * @param categoryId 세부 카테고리(depth 3) ID
 */
public record ImageGenerationRequest(JsonNode generationGroupId, String name, JsonNode categoryId,
		String keyFeatures, List<String> keywords) {

	public static final ImageGenerationRequest EMPTY = new ImageGenerationRequest(null, null, null, null, null);

}
