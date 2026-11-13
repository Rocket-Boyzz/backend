package com.naeilmarket.rocket.virtualorder.persistence;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 내 가상 주문 목록의 커서. 마지막 항목의 (createdAt, id)를 JSON으로 만들어 base64url(패딩 없음)로 감싼 불투명 문자열이다.
 * 클라이언트는 받은 값을 그대로 다음 요청의 {@code cursor}로 보낸다.
 *
 * <p>
 * 형식은 등록 건 목록(ProductDraftCursor)·장보기 목록(ShoppingProductCursor)의 임시 규칙과 같다. 그 클래스들은 시각 필드 이름이
 * 달라(updatedAt·listedAt) 재사용하지 않고 같은 방식으로 따로 둔다. 공통 페이지네이션 규칙은 ROC-14에서 정한다
 * (ADR 2026-11-02-virtual-order-lookup).
 */
public record VirtualOrderCursor(Instant createdAt, UUID id) {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	// 커서 시각으로 받는 범위(연도 1~9999). java.time은 이보다 넓은 값도 읽지만 PostgreSQL에 넘기면 범위 오류가 나거나
	// 달력 변환이 어긋난다. 서버가 만든 커서는 언제나 이 범위 안이다.
	private static final Instant MIN_CREATED_AT = Instant.parse("0001-01-01T00:00:00Z");

	private static final Instant MAX_CREATED_AT = Instant.parse("9999-12-31T23:59:59.999999Z");

	public String encode() {
		byte[] json = JSON.writeValueAsBytes(new Payload(this.createdAt.toString(), this.id.toString()));
		return Base64.getUrlEncoder().withoutPadding().encodeToString(json);
	}

	/**
	 * 커서 문자열을 해석한다. base64url·JSON·시각·UUID 중 하나라도 맞지 않거나, 시각이 연도 1~9999 밖이거나 마이크로초보다
	 * 정밀하면(서버가 만들 수 없는 값) 빈 값.
	 */
	public static Optional<VirtualOrderCursor> decode(String cursor) {
		try {
			byte[] json = Base64.getUrlDecoder().decode(cursor.getBytes(StandardCharsets.US_ASCII));
			Payload payload = JSON.readValue(json, Payload.class);
			if (payload == null || payload.createdAt() == null || payload.id() == null) {
				return Optional.empty();
			}
			Instant createdAt = Instant.parse(payload.createdAt());
			if (createdAt.isBefore(MIN_CREATED_AT) || createdAt.isAfter(MAX_CREATED_AT)
					|| createdAt.getNano() % 1_000 != 0) {
				return Optional.empty();
			}
			return Optional.of(new VirtualOrderCursor(createdAt, UUID.fromString(payload.id())));
		}
		catch (IllegalArgumentException | DateTimeParseException | JacksonException ex) {
			// 잘못된 커서는 호출한 쪽에서 400 INVALID_INPUT으로 응답한다. 원문은 로그에 남기지 않는다.
			return Optional.empty();
		}
	}

	private record Payload(String createdAt, String id) {
	}

}
