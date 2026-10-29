package com.naeilmarket.rocket.productimage.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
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

	private static final Logger logger = LoggerFactory.getLogger(ImageStorageConfig.class);

	@Bean
	ImageStorage imageStorage(StorageProperties properties) {
		return switch (properties.type()) {
			case LOCAL -> {
				// 로컬 폴더는 서버 한 대의 디스크라 배포 환경에서 쓰면 이미지가 사라지거나 서버마다 달라진다.
				logger.warn("Image storage type is local (development only). Production requires STORAGE_TYPE=s3.");
				yield new LocalImageStorage(properties.local().dir(), properties.publicBaseUrl());
			}
			case S3 -> new S3ImageStorage(s3Client(properties.s3()), properties.s3().bucket(),
					properties.publicBaseUrl());
		};
	}

	// 자격 증명 공급자를 지정하지 않아 SDK 기본 체인(환경변수 → 시스템 속성 → 프로필 → 컨테이너·EC2 IAM 역할)을 쓴다.
	private static S3Client s3Client(StorageProperties.S3 s3) {
		if (s3.region() == null || s3.region().isBlank()) {
			throw new IllegalStateException("rocket.storage.s3.region (S3_REGION) must not be blank");
		}
		return S3Client.builder()
			.region(Region.of(s3.region().strip()))
			.overrideConfiguration(s3Overrides(s3))
			.build();
	}

	/**
	 * 호출 시간·시도 시간 상한과 재시도 횟수(표준 재시도 전략, 최대 시도 = 재시도 + 1).
	 */
	static ClientOverrideConfiguration s3Overrides(StorageProperties.S3 s3) {
		return ClientOverrideConfiguration.builder()
			.apiCallTimeout(s3.apiCallTimeout())
			.apiCallAttemptTimeout(s3.apiCallAttemptTimeout())
			.retryStrategy(AwsRetryStrategy.standardRetryStrategy().toBuilder().maxAttempts(s3.maxRetries() + 1).build())
			.build();
	}

}
