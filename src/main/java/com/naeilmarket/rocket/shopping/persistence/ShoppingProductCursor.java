package com.naeilmarket.rocket.shopping.persistence;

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
 * 정렬 키가 같은 (listedAt, id)라 기업의 자사 상품 목록(ROC-194)도 이 클래스를 그대로 쓴다.
 */
public record ShoppingProductCursor(Instant listedAt, UUID id) {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	// 커서 시각으로 받는 범위(연도 1~9999). java.time은 이보다 넓은 값(+10000년, 기원전)도 읽지만 PostgreSQL에 넘기면
	// 범위 오류가 나거나 달력 변환이 어긋난다. 서버가 만든 커서는 언제나 이 범위 안이다.
	private static final Instant MIN_LISTED_AT = Instant.parse("0001-01-01T00:00:00Z");

	private static final Instant MAX_LISTED_AT = Instant.parse("9999-12-31T23:59:59.999999Z");

	public String encode() {
		byte[] json = JSON.writeValueAsBytes(new Payload(this.listedAt.toString(), this.id.toString()));
		return Base64.getUrlEncoder().withoutPadding().encodeToString(json);
	}

	/**
	 * 커서 문자열을 해석한다. base64url·JSON·시각·UUID 중 하나라도 맞지 않거나, 시각이 연도 1~9999 밖이거나 마이크로초보다
	 * 정밀하면(서버가 만들 수 없는 값) 빈 값.
	 */
	public static Optional<ShoppingProductCursor> decode(String cursor) {
		try {
			byte[] json = Base64.getUrlDecoder().decode(cursor.getBytes(StandardCharsets.US_ASCII));
			Payload payload = JSON.readValue(json, Payload.class);
			if (payload == null || payload.listedAt() == null || payload.id() == null) {
				return Optional.empty();
			}
			Instant listedAt = Instant.parse(payload.listedAt());
			if (listedAt.isBefore(MIN_LISTED_AT) || listedAt.isAfter(MAX_LISTED_AT) || listedAt.getNano() % 1_000 != 0) {
				return Optional.empty();
			}
			return Optional.of(new ShoppingProductCursor(listedAt, UUID.fromString(payload.id())));
		}
		catch (IllegalArgumentException | DateTimeParseException | JacksonException ex) {
			// 원문은 로그에 남기지 않는다.
			return Optional.empty();
		}
	}

	private record Payload(String listedAt, String id) {
	}

}
