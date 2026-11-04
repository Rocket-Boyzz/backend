package com.naeilmarket.rocket.naver;

import java.util.Objects;

/**
 * 네이버 요청 하나의 결과. 성공하면 값, 실패하면 이유만 있다. 실패를 예외로 던지지 않는 이유: 1차 분석은 네이버가 모두 실패해도 작업을 멈추지 않고
 * 항목별 {@code failed}로 넘긴다(공통 ADR-014·025).
 *
 * @param value 성공한 값. 실패면 {@code null}
 * @param error 실패 이유. 성공이면 {@code null}
 */
public record NaverResult<T>(T value, NaverErrorCode error) {

	public static <T> NaverResult<T> ok(T value) {
		return new NaverResult<>(Objects.requireNonNull(value, "value"), null);
	}

	public static <T> NaverResult<T> failed(NaverErrorCode error) {
		return new NaverResult<>(null, Objects.requireNonNull(error, "error"));
	}

	public boolean isOk() {
		return this.error == null;
	}

	// 값에는 검색어가 들어 있어 로그에 남기지 않는다.
	@Override
	public String toString() {
		return "NaverResult[" + (isOk() ? "ok" : this.error.name()) + "]";
	}

}
