package com.naeilmarket.rocket.consumer.entity;

import java.util.Optional;

import jakarta.persistence.AttributeConverter;

/**
 * 소비자 성별(08). 저장·응답 값은 {@link #label()} 문자열 그대로다.
 */
public enum Gender {

	FEMALE("여"),
	MALE("남");

	private final String label;

	Gender(String label) {
		this.label = label;
	}

	public String label() {
		return this.label;
	}

	public static Optional<Gender> fromLabel(String label) {
		for (Gender gender : values()) {
			if (gender.label.equals(label)) {
				return Optional.of(gender);
			}
		}
		return Optional.empty();
	}

	/**
	 * consumer.gender 컬럼(text + CHECK)과 변환한다.
	 */
	public static class Converter implements AttributeConverter<Gender, String> {

		@Override
		public String convertToDatabaseColumn(Gender attribute) {
			return (attribute != null) ? attribute.label : null;
		}

		@Override
		public Gender convertToEntityAttribute(String dbData) {
			if (dbData == null) {
				return null;
			}
			return fromLabel(dbData).orElseThrow(() -> new IllegalStateException("Unknown gender in DB"));
		}

	}

}
