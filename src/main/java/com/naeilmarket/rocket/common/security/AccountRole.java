package com.naeilmarket.rocket.common.security;

import java.util.Optional;

/**
 * 계정 역할. JWT {@code role} 클레임에는 {@link #code()} 값을 쓴다.
 */
public enum AccountRole {

	CONSUMER("consumer"),
	COMPANY("company"),
	OPERATOR("operator");

	private final String code;

	AccountRole(String code) {
		this.code = code;
	}

	public String code() {
		return this.code;
	}

	public static Optional<AccountRole> fromCode(String code) {
		for (AccountRole role : values()) {
			if (role.code.equals(code)) {
				return Optional.of(role);
			}
		}
		return Optional.empty();
	}

}
