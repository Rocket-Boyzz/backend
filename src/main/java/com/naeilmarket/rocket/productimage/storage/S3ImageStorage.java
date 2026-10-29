package com.naeilmarket.rocket.productimage.storage;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import org.springframework.core.io.InputStreamSource;

/**
 * AWS S3에 파일을 두는 저장소({@code rocket.storage.type=s3}, ADR-020). 자격 증명은 {@link S3Client}를 만들 때 SDK 기본
 * 체인(환경변수·IAM 역할)이 읽는다. 버킷 공개 여부·서명 URL은 정하지 않았다(ADR-022 배포 구성과 함께 정한다).
 *
 * <p>
 * 받은 {@link S3Client}를 이 객체가 닫는다(빈 소멸 때 {@link #close()}).
 */
public class S3ImageStorage implements ImageStorage, AutoCloseable {

	private final S3Client client;

	private final String bucket;

	private final PublicBaseUrl publicBaseUrl;

	public S3ImageStorage(S3Client client, String bucket, String publicBaseUrl) {
		if (bucket == null || bucket.isBlank()) {
			throw new IllegalStateException("rocket.storage.s3.bucket (S3_BUCKET) must not be blank");
		}
		this.client = client;
		this.bucket = bucket.strip();
		this.publicBaseUrl = new PublicBaseUrl(publicBaseUrl);
	}

	@Override
	public void put(String key, InputStreamSource content, long length, String contentType) {
		PutObjectRequest request = PutObjectRequest.builder()
			.bucket(this.bucket)
			.key(key)
			.contentType(contentType)
			.contentLength(length)
			.build();
		// SDK가 시도할 때마다 공급자를 다시 불러 처음부터 읽는다(이전 스트림은 SDK가 닫는다).
		ContentStreamProvider provider = ContentStreamProvider.fromInputStreamSupplier(() -> open(content));
		try {
			this.client.putObject(request, RequestBody.fromContentProvider(provider, length, contentType));
		}
		catch (SdkException | UncheckedIOException ex) {
			throw new ImageStorageException("S3 put failed: " + key, ex);
		}
	}

	@Override
	public void delete(String key) {
		try {
			this.client.deleteObject(DeleteObjectRequest.builder().bucket(this.bucket).key(key).build());
		}
		catch (SdkException ex) {
			throw new ImageStorageException("S3 delete failed: " + key, ex);
		}
	}

	@Override
	public String publicUrl(String key) {
		return this.publicBaseUrl.resolve(key);
	}

	private static InputStream open(InputStreamSource content) {
		try {
			return content.getInputStream();
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	@Override
	public void close() {
		this.client.close();
	}

}
