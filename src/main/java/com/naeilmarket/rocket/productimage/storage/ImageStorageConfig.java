package com.naeilmarket.rocket.productimage.storage;

import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * {@code rocket.storage.type}에 맞는 {@link ImageStorage}를 하나 만든다. 설정이 빠졌으면(S3 버킷·리전, 공개 주소) 기동하지
 * 않는다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(StorageProperties.class)
public class ImageStorageConfig {

	@Bean
	ImageStorage imageStorage(StorageProperties properties) {
		return switch (properties.type()) {
			case LOCAL -> new LocalImageStorage(properties.local().dir(), properties.publicBaseUrl());
			case S3 -> new S3ImageStorage(s3Client(properties.s3()), properties.s3().bucket(),
					properties.publicBaseUrl());
		};
	}

	// 자격 증명 공급자를 지정하지 않아 SDK 기본 체인(환경변수 → 시스템 속성 → 프로필 → 컨테이너·EC2 IAM 역할)을 쓴다.
	private static S3Client s3Client(StorageProperties.S3 s3) {
		if (s3.region() == null || s3.region().isBlank()) {
			throw new IllegalStateException("rocket.storage.s3.region (S3_REGION) must not be blank");
		}
		return S3Client.builder().region(Region.of(s3.region().strip())).build();
	}

}
