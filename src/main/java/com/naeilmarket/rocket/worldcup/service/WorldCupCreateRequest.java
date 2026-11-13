package com.naeilmarket.rocket.worldcup.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.shopping.search.SearchText;

/**
 * 월드컵 등록 요청 본문({@code POST /company/world-cups})을 검증하고 요청 해시를 만든다. DB를 보지 않는다(ROC-287, ADR
 * 2026-11-12-company-world-cup-api).
 *
 * <p>
 * 본문은 JSON 값 그대로 받는다. DTO로 받으면 {@code title}이 숫자인 본문이 Jackson에서 먼저 실패해 틀린 항목을 {@code details.fields}로
 * 모아 알릴 수 없다. 검사 순서는 형식({@code INVALID_INPUT}, 틀린 항목을 모두 모음) → 후보 개수({@code WORLD_CUP_CANDIDATE_COUNT})다.
 * 후보 규칙(중복·진열 상태·자사 상품)은 DB를 봐야 해서 서비스가 이어서 확인한다.
 *
 * <p>
 * 길이는 DB CHECK({@code char_length}, V13)와 같은 코드 포인트 수로 센다(UTF-16 길이가 아니다, ROC-286 ADR (e)).
 */
final class WorldCupCreateRequest {

	/** 후보는 정확히 8개다(공통 ADR-070). */
	static final int REQUIRED_CANDIDATES = 8;

	static final int MAX_TITLE_LENGTH = 30;

	static final int MAX_DESCRIPTION_LENGTH = 40;

	// 틀린 원소가 아주 많은 본문이 응답을 키우지 않게 알려 주는 개수를 제한한다.
	private static final int MAX_REPORTED_ELEMENTS = 10;

	static final String METHOD = "POST";

	static final String PATH = "/api/v1/company/world-cups";

	// UUID.fromString은 "1-1-1-1-1" 같은 줄인 형식도 받아 주므로 8-4-4-4-12 자리를 직접 확인한다.
	private static final Pattern UUID_FORMAT = Pattern
		.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

	private static final char NUL = '\u0000';

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private WorldCupCreateRequest() {
	}

	/**
	 * @param title 앞뒤 공백을 지운 1~30자
	 * @param description 앞뒤 공백을 지운 40자 이하. 없거나 공백뿐이면 {@code null}
	 * @param productIds 요청 순서대로의 상품 ID(8개, 중복 가능 - 중복은 서비스가 후보 규칙으로 거부한다)
	 */
	record Validated(String title, String description, List<UUID> productIds) {
	}

	/**
	 * @throws BusinessException 형식 오류가 하나라도 있으면 {@code INVALID_INPUT}(details.fields에 모두), 형식은 맞지만 후보가 8개가
	 * 아니면 {@code WORLD_CUP_CANDIDATE_COUNT}
	 */
	static Validated validate(JsonNode body) {
		JsonNode object = (body != null && body.isObject()) ? body : null;
		List<Map<String, String>> fields = new ArrayList<>();
		String title = title(member(object, "title"), fields);
		String description = description(member(object, "description"), fields);
		List<UUID> productIds = productIds(member(object, "productIds"), fields);
		if (!fields.isEmpty()) {
			throw new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
					Map.of("fields", fields));
		}
		if (productIds.size() != REQUIRED_CANDIDATES) {
			throw new BusinessException(ErrorCode.WORLD_CUP_CANDIDATE_COUNT,
					ErrorCode.WORLD_CUP_CANDIDATE_COUNT.message(),
					Map.of("required", REQUIRED_CANDIDATES, "actual", productIds.size()));
		}
		return new Validated(title, description, productIds);
	}

	private static String title(JsonNode node, List<Map<String, String>> fields) {
		if (node == null) {
			fields.add(field("title", "제목을 입력해 주세요."));
			return null;
		}
		if (!node.isString()) {
			fields.add(field("title", "제목은 문자열로 입력해 주세요."));
			return null;
		}
		String title = node.asString().strip();
		if (title.indexOf(NUL) >= 0) {
			fields.add(field("title", "제목에 사용할 수 없는 문자가 있습니다."));
			return null;
		}
		if (isBlankText(title)) {
			fields.add(field("title", "제목을 입력해 주세요."));
			return null;
		}
		if (SearchText.length(title) > MAX_TITLE_LENGTH) {
			fields.add(field("title", "제목은 " + MAX_TITLE_LENGTH + "자 이하로 입력해 주세요."));
			return null;
		}
		return title;
	}

	private static String description(JsonNode node, List<Map<String, String>> fields) {
		if (node == null) {
			return null;
		}
		if (!node.isString()) {
			fields.add(field("description", "설명은 문자열로 입력해 주세요."));
			return null;
		}
		String description = node.asString().strip();
		if (description.indexOf(NUL) >= 0) {
			fields.add(field("description", "설명에 사용할 수 없는 문자가 있습니다."));
			return null;
		}
		if (SearchText.length(description) > MAX_DESCRIPTION_LENGTH) {
			fields.add(field("description", "설명은 " + MAX_DESCRIPTION_LENGTH + "자 이하로 입력해 주세요."));
			return null;
		}
		return isBlankText(description) ? null : description;
	}

	private static List<UUID> productIds(JsonNode node, List<Map<String, String>> fields) {
		if (node == null || !node.isArray()) {
			fields.add(field("productIds", "후보 상품 ID를 배열로 입력해 주세요."));
			return List.of();
		}
		List<UUID> ids = new ArrayList<>(node.size());
		int reported = 0;
		for (int i = 0; i < node.size(); i++) {
			JsonNode element = node.get(i);
			if (element.isString() && UUID_FORMAT.matcher(element.asString()).matches()) {
				ids.add(UUID.fromString(element.asString()));
			}
			else if (reported++ < MAX_REPORTED_ELEMENTS) {
				fields.add(field("productIds[" + i + "]", "상품 ID 형식이 올바르지 않습니다."));
			}
		}
		return ids;
	}

	/**
	 * 요청 해시(Idempotency-Key로 "같은 요청"인지 가르는 값). 서버가 같게 보는 값은 같게 정규화해 JSON 한 줄로 만든 뒤
	 * {@link IdempotencyService#hash}에 넘긴다: 제목·설명은 앞뒤 공백을 지우고(설명은 없음·null·공백뿐이 같다), 후보는 순서를 저장하지 않으므로
	 * (공통 ADR-070) 순서를 무시하고 uuid는 소문자로 바꾼다. 본문의 필드 순서와 모르는 필드는 해시에 들어가지 않는다. 형식 오류가 있는
	 * 본문도 해시를 만든다(검사는 그 뒤 {@code IdempotencyService.execute} 안에서 한다).
	 */
	static String hash(JsonNode body) {
		JsonNode object = (body != null && body.isObject()) ? body : null;
		ObjectNode canonical = JSON.createObjectNode();
		canonicalText(canonical, "title", member(object, "title"), false);
		canonicalText(canonical, "description", member(object, "description"), true);
		JsonNode ids = member(object, "productIds");
		if (ids == null) {
			canonical.putNull("productIds");
		}
		else if (!ids.isArray()) {
			canonical.set("productIds", ids);
		}
		else {
			List<String> sorted = new ArrayList<>();
			for (JsonNode element : ids) {
				sorted.add(canonicalElement(element));
			}
			sorted.sort(null);
			ArrayNode array = canonical.putArray("productIds");
			sorted.forEach(array::add);
		}
		return IdempotencyService.hash(METHOD, PATH, JSON.writeValueAsString(canonical));
	}

	private static void canonicalText(ObjectNode canonical, String name, JsonNode node, boolean blankIsNull) {
		if (node == null) {
			canonical.putNull(name);
		}
		else if (node.isString()) {
			String stripped = node.asString().strip();
			if (blankIsNull && isBlankText(stripped)) {
				canonical.putNull(name);
			}
			else {
				canonical.put(name, stripped);
			}
		}
		else {
			canonical.set(name, node);
		}
	}

	private static String canonicalElement(JsonNode element) {
		if (element.isString() && UUID_FORMAT.matcher(element.asString()).matches()) {
			return element.asString().toLowerCase(Locale.ROOT);
		}
		// 형식이 틀린 원소는 JSON 표기 그대로 쓴다. 따옴표가 붙어 올바른 uuid 문자열과 겹치지 않는다.
		return element.toString();
	}

	/** 빠졌거나 JSON null이면 {@code null}, 아니면 그 값. */
	private static JsonNode member(JsonNode object, String name) {
		if (object == null) {
			return null;
		}
		JsonNode node = object.get(name);
		return (node == null || node.isNull() || node.isMissingNode()) ? null : node;
	}

	/** uuid 8-4-4-4-12 형식인지(대소문자 무관). 경로의 월드컵 ID 검사에도 같은 규칙을 쓴다. */
	static boolean isUuid(String value) {
		return UUID_FORMAT.matcher(value).matches();
	}

	/** 공백 문자(NBSP·전각 공백 포함)뿐이거나 비었는지. 장보기 검색의 공백 규칙과 같다. */
	private static boolean isBlankText(String value) {
		return SearchText.normalize(value).isEmpty();
	}

	private static Map<String, String> field(String name, String reason) {
		return Map.of("field", name, "reason", reason);
	}

}
