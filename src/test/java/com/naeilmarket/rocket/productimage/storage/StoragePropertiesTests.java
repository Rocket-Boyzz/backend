package com.naeilmarket.rocket.productimage.storage;

import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import com.naeilmarket.rocket.productimage.storage.StorageProperties.StorageType;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * .env에 키만 있고 값이 빈 경우(.env.example 그대로)와 소문자 값의 설정 바인딩을 확인한다.
 */
class StoragePropertiesTests {

	@Test
	@DisplayName("STORAGE_TYPE·IMAGE_PUBLIC_BASE_URL이 비면 local과 자리표시 공개 주소를 쓴다")
	void blankValuesFallBackToLocal() {
		StorageProperties properties = bind(Map.of("rocket.storage.type", "", "rocket.storage.public-base-url", ""));

		assertThat(properties.type()).isEqualTo(StorageType.LOCAL);
		assertThat(properties.publicBaseUrl()).isEqualTo(StorageProperties.LOCAL_PLACEHOLDER_BASE_URL);
		assertThat(properties.local().dir().normalize()).isEqualTo(Path.of("build", "local-storage"));
	}

	@Test
	@DisplayName("s3는 소문자로 쓰고, 공개 주소가 비어도 자리표시로 채우지 않는다(S3 저장소가 기동을 막는다)")
	void s3Settings() {
		StorageProperties properties = bind(Map.of("rocket.storage.type", "s3", "rocket.storage.public-base-url", "",
				"rocket.storage.s3.bucket", "rocket-images", "rocket.storage.s3.region", "ap-northeast-2"));

		assertThat(properties.type()).isEqualTo(StorageType.S3);
		assertThat(properties.publicBaseUrl()).isEmpty();
		assertThat(properties.s3().bucket()).isEqualTo("rocket-images");
		assertThat(properties.s3().region()).isEqualTo("ap-northeast-2");
		assertThat(properties.s3().apiCallTimeout()).isEqualTo(java.time.Duration.ofSeconds(30));
		assertThat(properties.s3().apiCallAttemptTimeout()).isEqualTo(java.time.Duration.ofSeconds(10));
		assertThat(properties.s3().maxRetries()).isEqualTo(2);
	}

	private static StorageProperties bind(Map<String, String> values) {
		return new Binder(new MapConfigurationPropertySource(values)).bindOrCreate("rocket.storage",
				StorageProperties.class);
	}

}
