package com.naeilmarket.rocket.productimage.storage;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.InputStreamSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * S3 저장소가 S3Client에 넘기는 요청과 오류 변환을 확인한다. 실제 S3·LocalStack에는 붙지 않는다(S3Client mock).
 */
class S3ImageStorageTests {

	private static final String KEY = "product-images/i1.jpg";

	private final S3Client client = mock(S3Client.class);

	private final S3ImageStorage storage = new S3ImageStorage(this.client, "rocket-images", "https://cdn.example/");

	@Test
	@DisplayName("put은 버킷·key·Content-Type·길이와 내용 스트림을 putObject로 보내고, 재시도에 대비해 스트림을 다시 열 수 있다")
	void putSendsObject() throws Exception {
		byte[] bytes = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3 };

		this.storage.put(KEY, new ByteArrayResource(bytes), bytes.length, "image/jpeg");

		ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
		ArgumentCaptor<RequestBody> body = ArgumentCaptor.forClass(RequestBody.class);
		verify(this.client).putObject(request.capture(), body.capture());
		assertThat(request.getValue().bucket()).isEqualTo("rocket-images");
		assertThat(request.getValue().key()).isEqualTo(KEY);
		assertThat(request.getValue().contentType()).isEqualTo("image/jpeg");
		assertThat(request.getValue().contentLength()).isEqualTo(6L);
		assertThat(body.getValue().optionalContentLength()).contains(6L);
		assertThat(body.getValue().contentType()).isEqualTo("image/jpeg");
		for (int attempt = 0; attempt < 2; attempt++) {
			try (InputStream in = body.getValue().contentStreamProvider().newStream()) {
				assertThat(in.readAllBytes()).isEqualTo(bytes);
			}
		}
	}

	@Test
	@DisplayName("S3 오류·클라이언트 오류는 ImageStorageException으로 감싼다")
	void putFailureIsWrapped() {
		when(this.client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
			.thenThrow(S3Exception.builder().message("Access Denied").statusCode(403).build())
			.thenThrow(SdkClientException.create("Unable to execute HTTP request"));

		for (int i = 0; i < 2; i++) {
			assertThatThrownBy(() -> this.storage.put(KEY, new ByteArrayResource(new byte[] { 1 }), 1, "image/jpeg"))
				.isInstanceOf(ImageStorageException.class)
				.hasMessageContaining(KEY);
		}
	}

	@Test
	@DisplayName("내용 스트림을 열지 못하면(UncheckedIOException) ImageStorageException으로 감싼다")
	void unreadableContentIsWrapped() {
		when(this.client.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenAnswer((invocation) -> {
			invocation.getArgument(1, RequestBody.class).contentStreamProvider().newStream();
			return null;
		});
		InputStreamSource unreadable = () -> {
			throw new IOException("temp file gone");
		};

		assertThatThrownBy(() -> this.storage.put(KEY, unreadable, 1, "image/jpeg"))
			.isInstanceOf(ImageStorageException.class);
	}

	@Test
	@DisplayName("S3 클라이언트에 호출·시도 시간 상한과 재시도 횟수(최대 시도 = 재시도 + 1)를 넣는다")
	void clientOverrides() {
		StorageProperties.S3 s3 = new StorageProperties.S3("rocket-images", "ap-northeast-2", Duration.ofSeconds(30),
				Duration.ofSeconds(10), 2);

		ClientOverrideConfiguration overrides = ImageStorageConfig.s3Overrides(s3);

		assertThat(overrides.apiCallTimeout()).contains(Duration.ofSeconds(30));
		assertThat(overrides.apiCallAttemptTimeout()).contains(Duration.ofSeconds(10));
		assertThat(overrides.retryStrategy()).hasValueSatisfying((strategy) -> assertThat(strategy.maxAttempts())
			.isEqualTo(3));
	}

	@Test
	@DisplayName("S3 시간 상한이 0 이하거나 재시도 횟수가 음수면 기동하지 않는다")
	void rejectsInvalidS3Limits() {
		assertThatThrownBy(() -> new StorageProperties.S3("b", "r", Duration.ZERO, Duration.ofSeconds(10), 2))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("api-call-timeout");
		assertThatThrownBy(() -> new StorageProperties.S3("b", "r", Duration.ofSeconds(30), Duration.ofSeconds(10), -1))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("max-retries");
	}

	@Test
	@DisplayName("delete는 버킷·key로 deleteObject를 부르고, 실패하면 ImageStorageException이다")
	void deleteObject() {
		this.storage.delete(KEY);

		ArgumentCaptor<DeleteObjectRequest> request = ArgumentCaptor.forClass(DeleteObjectRequest.class);
		verify(this.client).deleteObject(request.capture());
		assertThat(request.getValue().bucket()).isEqualTo("rocket-images");
		assertThat(request.getValue().key()).isEqualTo(KEY);

		when(this.client.deleteObject(any(DeleteObjectRequest.class)))
			.thenThrow(SdkClientException.create("Unable to execute HTTP request"));
		assertThatThrownBy(() -> this.storage.delete(KEY)).isInstanceOf(ImageStorageException.class);
	}

	@Test
	@DisplayName("공개 URL은 public-base-url(끝 / 제거) + / + key다")
	void publicUrl() {
		assertThat(this.storage.publicUrl(KEY)).isEqualTo("https://cdn.example/" + KEY);
	}

	@Test
	@DisplayName("버킷이나 공개 주소가 비면 만들지 않는다(기동 실패)")
	void requiresBucketAndBaseUrl() {
		assertThatThrownBy(() -> new S3ImageStorage(this.client, " ", "https://cdn.example"))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("S3_BUCKET");
		assertThatThrownBy(() -> new S3ImageStorage(this.client, "rocket-images", ""))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("IMAGE_PUBLIC_BASE_URL");
	}

}
