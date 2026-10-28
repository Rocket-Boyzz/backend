package com.naeilmarket.rocket.common.persistence;

import org.hibernate.exception.ConstraintViolationException;

import org.springframework.dao.DataIntegrityViolationException;

/**
 * DB 제약 위반 예외에서 어떤 제약을 어겼는지 꺼낸다. 중복 검사를 먼저 해도 동시에 들어온 요청은
 * UNIQUE 제약에 걸리므로, 서비스가 제약 이름을 보고 업무 오류 코드로 바꿀 때 쓴다.
 */
public final class UniqueConstraints {

	private UniqueConstraints() {
	}

	/**
	 * 예외가 지정한 제약 위반이면 {@code true}. 제약 이름은 PostgreSQL이 만든 이름
	 * (예: {@code consumer_nickname_key})이고, 대소문자는 구분하지 않는다.
	 */
	public static boolean isViolated(DataIntegrityViolationException ex, String constraintName) {
		for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
			if (cause instanceof ConstraintViolationException violation) {
				String violated = violation.getConstraintName();
				return violated != null && violated.equalsIgnoreCase(constraintName);
			}
		}
		return false;
	}

}
