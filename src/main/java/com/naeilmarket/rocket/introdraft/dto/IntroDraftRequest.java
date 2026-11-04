package com.naeilmarket.rocket.introdraft.dto;

import java.util.List;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.annotation.JsonDeserialize;

import com.naeilmarket.rocket.common.web.ExactDecimalNodeDeserializer;

/**
 * 상품 설명 초안 생성 요청(API 명세서 §6 {@code POST /intro-drafts}, 공통 ADR-033). 검증 전이라 모두 비어 있을 수 있다. 수정본 저장
 * 요청({@code RevisionInput})과 같은 이유로 숫자는 JSON 값 그대로 받는다.
 * <ul>
 * <li>{@code categoryId}·{@code price}: 숫자 필드로 받으면 Jackson이 소수를 잘라 정수로 바꾸거나(100.9 → 100) 형식 오류를 필수값
 * 검사보다 먼저 응답한다.</li>
 * <li>{@code totalAmount}: 선택. double을 거치지 않고 입력한 글자 그대로의 소수로 읽는다({@link ExactDecimalNodeDeserializer}).</li>
 * <li>{@code companyDescription}은 받지 않는다(ADR-033). 보내도 다른 알 수 없는 필드처럼 무시한다.</li>
 * </ul>
 *
 * @param description 기업이 이미 쓴 상품 설명(선택, FR-016)
 */
public record IntroDraftRequest(String name, JsonNode categoryId, JsonNode price, String unitLabel,
		String keyFeatures, String description, List<String> keywords,
		@JsonDeserialize(using = ExactDecimalNodeDeserializer.class) JsonNode totalAmount) {

	public static final IntroDraftRequest EMPTY = new IntroDraftRequest(null, null, null, null, null, null, null,
			null);

}
