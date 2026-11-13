package com.naeilmarket.rocket.worldcup.service;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 월드컵 등록 요청 본문의 검증과 요청 해시(ROC-287). DB와 HTTP 없이 본문 JSON만으로 확인한다.
 *
 * <p>
 * TC 시나리오 없음: ROC-287 — 기업 월드컵 API. 이 클래스는 .feature가 아직 없는 동안의 단위 테스트다.
 */
class WorldCupCreateRequestTests {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final List<String> EIGHT = java.util.stream.IntStream.range(0, 8)
		.mapToObj((i) -> UUID.randomUUID().toString())
		.toList();

	@Test
	@DisplayName("ROC-287: 제목·설명을 앞뒤 공백을 지워 읽고 설명이 공백뿐이면 null이며 후보는 요청 순서를 지킨다")
	void validatesAndNormalizes() {
		WorldCupCreateRequest.Validated validated = WorldCupCreateRequest
			.validate(body("{\"title\":\"  제목  \",\"description\":\" 　 \",\"productIds\":" + ids(EIGHT) + "}"));

		assertThat(validated.title()).isEqualTo("제목");
		assertThat(validated.description()).isNull();
		assertThat(validated.productIds()).extracting(UUID::toString).containsExactlyElementsOf(EIGHT);
	}

	@Test
	@DisplayName("ROC-287: NBSP·전각 공백뿐인 제목도 빈 제목이다(INVALID_INPUT)")
	void unicodeSpacesOnlyTitleIsBlank() {
		assertThatThrownBy(() -> WorldCupCreateRequest
			.validate(body("{\"title\":\" 　\",\"productIds\":" + ids(EIGHT) + "}")))
			.isInstanceOfSatisfying(BusinessException.class,
					(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
	}

	@Test
	@DisplayName("ROC-287: 후보가 8개가 아니면 형식이 맞아도 WORLD_CUP_CANDIDATE_COUNT, details에 required·actual")
	void countError() {
		assertThatThrownBy(() -> WorldCupCreateRequest
			.validate(body("{\"title\":\"제목\",\"productIds\":" + ids(EIGHT.subList(0, 7)) + "}")))
			.isInstanceOfSatisfying(BusinessException.class, (ex) -> {
				assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.WORLD_CUP_CANDIDATE_COUNT);
				assertThat(ex.getDetails()).containsEntry("required", 8).containsEntry("actual", 7);
			});
	}

	@Test
	@DisplayName("ROC-287: 틀린 원소가 아주 많아도 알려 주는 개수는 10개까지다")
	void reportedElementErrorsAreCapped() {
		String bad = "[" + "\"x\",".repeat(99) + "\"x\"]";

		assertThatThrownBy(() -> WorldCupCreateRequest.validate(body("{\"title\":\"제목\",\"productIds\":" + bad + "}")))
			.isInstanceOfSatisfying(BusinessException.class, (ex) -> assertThat((List<?>) ex.getDetails().get("fields"))
				.hasSize(10));
	}

	@Test
	@DisplayName("ROC-287: 해시는 앞뒤 공백·후보 순서·uuid 대소문자·필드 순서·모르는 필드와 설명의 없음/null/공백뿐을 같게 본다")
	void hashIgnoresEquivalentDifferences() {
		String base = WorldCupCreateRequest
			.hash(body("{\"title\":\"제목\",\"productIds\":" + ids(EIGHT) + "}"));

		List<String> reversedUpper = EIGHT.reversed().stream().map(String::toUpperCase).toList();
		assertThat(WorldCupCreateRequest.hash(body("{\"productIds\":" + ids(reversedUpper)
				+ ",\"description\":null,\"title\":\" 제목 \",\"companyId\":\"무시\"}"))).isEqualTo(base);
		assertThat(WorldCupCreateRequest
			.hash(body("{\"title\":\"제목\",\"description\":\"  \",\"productIds\":" + ids(EIGHT) + "}")))
			.isEqualTo(base);
	}

	@Test
	@DisplayName("ROC-287: 해시는 제목·설명·후보가 다르면 달라지고, 줄바꿈이 든 값이 다른 필드와 섞이지 않는다")
	void hashDistinguishesDifferentRequests() {
		String base = WorldCupCreateRequest
			.hash(body("{\"title\":\"제목\",\"description\":\"설명\",\"productIds\":" + ids(EIGHT) + "}"));

		assertThat(WorldCupCreateRequest
			.hash(body("{\"title\":\"제목2\",\"description\":\"설명\",\"productIds\":" + ids(EIGHT) + "}")))
			.isNotEqualTo(base);
		assertThat(WorldCupCreateRequest
			.hash(body("{\"title\":\"제목\",\"description\":\"설명2\",\"productIds\":" + ids(EIGHT) + "}")))
			.isNotEqualTo(base);
		List<String> changed = new java.util.ArrayList<>(EIGHT);
		changed.set(0, UUID.randomUUID().toString());
		assertThat(WorldCupCreateRequest
			.hash(body("{\"title\":\"제목\",\"description\":\"설명\",\"productIds\":" + ids(changed) + "}")))
			.isNotEqualTo(base);
		assertThat(WorldCupCreateRequest
			.hash(body("{\"title\":\"가\\n나\",\"productIds\":" + ids(EIGHT) + "}")))
			.isNotEqualTo(WorldCupCreateRequest
				.hash(body("{\"title\":\"가\",\"description\":\"나\",\"productIds\":" + ids(EIGHT) + "}")));
	}

	@Test
	@DisplayName("ROC-287: 본문이 없거나 객체가 아니어도 해시를 만든다(검사는 그 뒤)")
	void hashOfAbsentOrNonObjectBody() {
		assertThat(WorldCupCreateRequest.hash(null)).isNotEmpty();
		assertThat(WorldCupCreateRequest.hash(body("[]"))).isEqualTo(WorldCupCreateRequest.hash(null));
	}

	private static JsonNode body(String json) {
		return JSON.readTree(json);
	}

	private static String ids(List<String> ids) {
		return JSON.writeValueAsString(ids);
	}

}
