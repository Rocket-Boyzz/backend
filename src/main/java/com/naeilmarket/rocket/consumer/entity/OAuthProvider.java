package com.naeilmarket.rocket.consumer.entity;

import java.util.Optional;

import jakarta.persistence.AttributeConverter;

/**
 * 소비자 로그인 수단(카카오·네이버·Google OAuth). 저장 값은 {@link #code()} 문자열 그대로다.
 */
public enum OAuthProvider {

	KAKAO("kakao"),
	NAVER("naver"),
	GOOGLE("google");

	private final String code;

	OAuthProvider(String code) {
		this.code = code;
	}

	public String code() {
		return this.code;
	}

	public static Optional<OAuthProvider> fromCode(String code) {
		for (OAuthProvider provider : values()) {
			if (provider.code.equals(code)) {
				return Optional.of(provider);
			}
		}
		return Optional.empty();
	}

	/**
	 * "consumerIdentity".provider 컬럼(text + CHECK)과 변환한다.
	 */
	public static class Converter implements AttributeConverter<OAuthProvider, String> {

		@Override
		public String convertToDatabaseColumn(OAuthProvider attribute) {
			return (attribute != null) ? attribute.code : null;
		}

		@Override
		public OAuthProvider convertToEntityAttribute(String dbData) {
			if (dbData == null) {
				return null;
			}
			return fromCode(dbData).orElseThrow(() -> new IllegalStateException("Unknown provider in DB"));
		}

	}

}
