package com.naeilmarket.rocket.productimage.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * 상품 이미지 업로드 설정({@code rocket.product-image.*}).
 *
 * <p>
 * 최대 크기는 잠정값이다(API 명세서 §6 "PoC는 5MB 이하", 08 S-17 미정). 바꾸면 Spring multipart 한도
 * ({@code spring.servlet.multipart.max-file-size}·{@code max-request-size})를 이 값보다 크게 함께 바꾼다. 한도가 더 작으면
 * 최대 크기 근처의 파일이 이 검사까지 오지 못한다(그래도 응답은 같은 IMAGE_TOO_LARGE다).
 *
 * @param maxBytes 받을 수 있는 최대 파일 크기. 단위 없이 쓰면 바이트(예: {@code 5MB}, {@code 5242880})
 */
@ConfigurationProperties(prefix = "rocket.product-image")
public record ProductImageProperties(@DefaultValue("5MB") DataSize maxBytes) {

	public ProductImageProperties {
		// DB byteSize 컬럼이 integer라 int 범위 안이어야 한다.
		if (maxBytes == null || maxBytes.toBytes() <= 0 || maxBytes.toBytes() > Integer.MAX_VALUE) {
			throw new IllegalStateException("rocket.product-image.max-bytes must be between 1 byte and 2GB");
		}
	}

}
