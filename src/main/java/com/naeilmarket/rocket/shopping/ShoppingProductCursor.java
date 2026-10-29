package com.naeilmarket.rocket.shopping;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 장보기 상품 목록의 커서. 마지막 항목의 (listedAt, id)를 JSON으로 만들어 base64url(패딩 없음)로 감싼 불투명 문자열이다.
 * 클라이언트는 받은 값을 그대로 다음 요청의 {@code cursor}로 보낸다.
 *
 * <p>
 * 형식은 상품 등록 건 목록(ROC-113)의 임시 규칙과 같다. 공통 페이지네이션 규칙은 ROC-14에서 정한다.
 */
record ShoppingProductCursor(Instant listedAt, UUID id) {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	String encode() {
		byte[] json = JSON.writeValueAsBytes(new Payload(this.listedAt.toString(), this.id.toString()));
		return Base64.getUrlEncoder().withoutPadding().encodeToString(json);
	}

	/**
	 * 커서 문자열을 해석한다. base64url·JSON·시각·UUID 중 하나라도 맞지 않으면 빈 값.
	 */
	static Optional<ShoppingProductCursor> decode(String cursor) {
		try {
			byte[] json = Base64.getUrlDecoder().decode(cursor.getBytes(StandardCharsets.US_ASCII));
			Payload payload = JSON.readValue(json, Payload.class);
			if (payload == null || payload.listedAt() == null || payload.id() == null) {
				return Optional.empty();
			}
			return Optional
				.of(new ShoppingProductCursor(Instant.parse(payload.listedAt()), UUID.fromString(payload.id())));
		}
		catch (IllegalArgumentException | DateTimeParseException | JacksonException ex) {
			// 원문은 로그에 남기지 않는다.
			return Optional.empty();
		}
	}

	private record Payload(String listedAt, String id) {
	}

}
