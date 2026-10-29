package com.naeilmarket.rocket.consumer.entity;

import java.util.Optional;

import jakarta.persistence.AttributeConverter;

/**
 * 소비자 연령대 6구간(03 FR-001, 2026-10-21 정합성 결정). 저장·응답 값은 {@link #label()} 문자열 그대로다.
 */
public enum AgeGroup {

	TEENS("10대"),
	TWENTIES("20대"),
	THIRTIES("30대"),
	FORTIES("40대"),
	FIFTIES("50대"),
	SIXTY_AND_OVER("60세 이상");

	private final String label;

	AgeGroup(String label) {
		this.label = label;
	}

	public String label() {
		return this.label;
	}

	public static Optional<AgeGroup> fromLabel(String label) {
		for (AgeGroup ageGroup : values()) {
			if (ageGroup.label.equals(label)) {
				return Optional.of(ageGroup);
			}
		}
		return Optional.empty();
	}

	/**
	 * consumer."ageGroup" 컬럼(text + CHECK)과 변환한다.
	 */
	public static class Converter implements AttributeConverter<AgeGroup, String> {

		@Override
		public String convertToDatabaseColumn(AgeGroup attribute) {
			return (attribute != null) ? attribute.label : null;
		}

		@Override
		public AgeGroup convertToEntityAttribute(String dbData) {
			if (dbData == null) {
				return null;
			}
			return fromLabel(dbData).orElseThrow(() -> new IllegalStateException("Unknown ageGroup in DB"));
		}

	}

}
