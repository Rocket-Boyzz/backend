package com.naeilmarket.rocket.productdraft;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 등록 건 목록의 커서. 마지막 항목의 (updatedAt, id)를 JSON으로 만들어 base64url(패딩 없음)로 감싼 불투명 문자열이다.
 * 클라이언트는 받은 값을 그대로 다음 요청의 {@code cursor}로 보낸다.
 *
 * <p>
 * 이 형식은 이 목록에만 임시로 쓴다. 공통 페이지네이션 규칙은 ROC-14에서 정한다(ADR 2026-10-29-product-draft-api).
 */
record ProductDraftCursor(Instant updatedAt, UUID id) {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	String encode() {
		byte[] json = JSON.writeValueAsBytes(new Payload(this.updatedAt.toString(), this.id.toString()));
		return Base64.getUrlEncoder().withoutPadding().encodeToString(json);
	}

	/**
	 * 커서 문자열을 해석한다. base64url·JSON·시각·UUID 중 하나라도 맞지 않으면 빈 값.
	 */
	static Optional<ProductDraftCursor> decode(String cursor) {
		try {
			byte[] json = Base64.getUrlDecoder().decode(cursor.getBytes(StandardCharsets.US_ASCII));
			Payload payload = JSON.readValue(json, Payload.class);
			if (payload == null || payload.updatedAt() == null || payload.id() == null) {
				return Optional.empty();
			}
			return Optional.of(new ProductDraftCursor(Instant.parse(payload.updatedAt()), UUID.fromString(payload.id())));
		}
		catch (IllegalArgumentException | DateTimeParseException | JacksonException ex) {
			// 잘못된 커서는 호출한 쪽에서 400 INVALID_INPUT으로 응답한다. 원문은 로그에 남기지 않는다.
			return Optional.empty();
		}
	}

	private record Payload(String updatedAt, String id) {
	}

}
