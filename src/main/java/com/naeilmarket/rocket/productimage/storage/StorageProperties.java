package com.naeilmarket.rocket.productimage.storage;

import java.nio.file.Path;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 이미지 저장소 설정({@code rocket.storage.*}). S3 자격 증명은 여기에 두지 않는다. AWS SDK 기본 체인(환경변수
 * AWS_ACCESS_KEY_ID·AWS_SECRET_ACCESS_KEY, IAM 역할 등)이 읽는다(ADR-018).
 *
 * <p>
 * {@code .env}에 키만 있고 값이 비어 있어도 로컬 개발은 기동하도록, 종류가 비면 {@code local}, 로컬의 공개 주소가 비면
 * {@link #LOCAL_PLACEHOLDER_BASE_URL}을 쓴다. S3는 공개 주소가 비면 기동하지 않는다.
 *
 * @param type 저장소 종류. {@code local}(기본)·{@code s3}
 * @param publicBaseUrl 공개 주소 앞부분. 공개 URL = 이 값 + "/" + storageKey
 * @param local 로컬 폴더 저장 설정
 * @param s3 S3 저장 설정
 */
@ConfigurationProperties(prefix = "rocket.storage")
public record StorageProperties(StorageType type, String publicBaseUrl, @DefaultValue Local local,
		@DefaultValue S3 s3) {

	/**
	 * 로컬 저장소의 공개 주소 자리표시. 이 주소로 파일을 내려 주는 엔드포인트는 없다(범위 밖).
	 */
	static final String LOCAL_PLACEHOLDER_BASE_URL = "http://localhost:8080/local-storage";

	public StorageProperties {
		if (type == null) {
			type = StorageType.LOCAL;
		}
		if ((publicBaseUrl == null || publicBaseUrl.isBlank()) && type == StorageType.LOCAL) {
			publicBaseUrl = LOCAL_PLACEHOLDER_BASE_URL;
		}
	}

	public enum StorageType {

		LOCAL, S3

	}

	/**
	 * @param dir 파일을 둘 폴더. 저장소에 커밋되지 않는 곳(기본 {@code ./build/local-storage})
	 */
	public record Local(@DefaultValue("./build/local-storage") Path dir) {
	}

	/**
	 * S3 설정. 저장소가 느리거나 응답하지 않을 때 요청 스레드가 오래 묶이지 않도록 호출 시간·재시도에 상한을 둔다.
	 * @param bucket 버킷 이름
	 * @param region 리전(예: ap-northeast-2)
	 * @param apiCallTimeout 재시도를 포함한 put·delete 한 번의 전체 시간 상한
	 * @param apiCallAttemptTimeout 시도 한 번의 시간 상한
	 * @param maxRetries 처음 시도 뒤 재시도 횟수(0이면 재시도 없음)
	 */
	public record S3(String bucket, String region, @DefaultValue("30s") Duration apiCallTimeout,
			@DefaultValue("10s") Duration apiCallAttemptTimeout, @DefaultValue("2") int maxRetries) {

		public S3 {
			requirePositive(apiCallTimeout, "rocket.storage.s3.api-call-timeout");
			requirePositive(apiCallAttemptTimeout, "rocket.storage.s3.api-call-attempt-timeout");
			if (maxRetries < 0) {
				throw new IllegalStateException("rocket.storage.s3.max-retries must not be negative");
			}
		}

		private static void requirePositive(Duration value, String name) {
			if (value == null || value.isZero() || value.isNegative()) {
				throw new IllegalStateException(name + " must be a positive duration");
			}
		}

	}

}
