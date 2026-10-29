package com.naeilmarket.rocket.productimage.storage;

/**
 * 이미지 공개 주소의 앞부분({@code rocket.storage.public-base-url}). CloudFront·S3 공개 주소 등은 배포 때 설정한다.
 * 끝의 {@code /}는 떼고 저장해 key와 {@code /} 하나로 잇는다.
 */
record PublicBaseUrl(String value) {

	PublicBaseUrl {
		if (value == null || value.isBlank()) {
			throw new IllegalStateException("rocket.storage.public-base-url (IMAGE_PUBLIC_BASE_URL) must not be blank");
		}
		value = value.strip().replaceAll("/+$", "");
	}

	String resolve(String key) {
		return this.value + "/" + key;
	}

}
