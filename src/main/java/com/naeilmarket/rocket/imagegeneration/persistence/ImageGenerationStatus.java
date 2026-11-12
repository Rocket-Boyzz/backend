package com.naeilmarket.rocket.imagegeneration.persistence;

/** 대표 이미지 생성 기록의 상태(ROC-303, {@code "productImageGeneration".status}). */
public enum ImageGenerationStatus {

	REQUESTED("requested"), COMPLETED("completed"), FAILED("failed");

	private final String dbValue;

	ImageGenerationStatus(String dbValue) {
		this.dbValue = dbValue;
	}

	public String dbValue() {
		return this.dbValue;
	}

	public static ImageGenerationStatus fromDb(String value) {
		for (ImageGenerationStatus status : values()) {
			if (status.dbValue.equals(value)) {
				return status;
			}
		}
		throw new IllegalArgumentException("unknown image generation status: " + value);
	}

}
