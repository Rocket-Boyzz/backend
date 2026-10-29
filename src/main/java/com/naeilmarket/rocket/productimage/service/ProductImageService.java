package com.naeilmarket.rocket.productimage.service;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import org.springframework.util.unit.DataSize;
import org.springframework.web.multipart.MultipartFile;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.productimage.config.ProductImageProperties;
import com.naeilmarket.rocket.productimage.entity.ProductImage;
import com.naeilmarket.rocket.productimage.persistence.ProductImageRepository;
import com.naeilmarket.rocket.productimage.storage.ImageStorage;
import com.naeilmarket.rocket.productimage.storage.ImageStorageException;

/**
 * 대표 이미지 업로드(API 명세서 §6 {@code POST /product-images}, ADR-020, ADR 2026-10-29-product-image-upload).
 *
 * <p>
 * 순서: 파일 확인(없음·빈 파일·여러 개 → 400 INVALID_INPUT) → 크기(400 IMAGE_TOO_LARGE) → 앞·끝부분으로 형식·최소 구조
 * 판정(400 UNSUPPORTED_IMAGE_TYPE) → 저장소 업로드(트랜잭션 밖, 실패 502 UPLOAD_FAILED) → DB insert. 업로드나 insert가 실패하면
 * 같은 key의 파일을 지우려고 시도한다(업로드는 시간 초과 뒤 실제로 저장됐을 수 있다).
 *
 * <p>
 * 파일 전체를 메모리에 올리지 않는다. 판정에는 앞·끝 몇 바이트만 읽고, 저장은 multipart 임시 파일에서 스트림으로 보낸다.
 * 로그에 파일 내용·원래 파일 이름을 남기지 않는다.
 */
@Service
@EnableConfigurationProperties(ProductImageProperties.class)
public class ProductImageService {

	public static final String FILE_PART = "file";

	private static final Logger logger = LoggerFactory.getLogger(ProductImageService.class);

	private static final String KEY_PREFIX = "product-images/";

	private final ProductImageRepository images;

	private final ImageStorage storage;

	private final long maxBytes;

	public ProductImageService(ProductImageRepository images, ImageStorage storage,
			ProductImageProperties properties) {
		this.images = images;
		this.storage = storage;
		this.maxBytes = properties.maxBytes().toBytes();
	}

	/**
	 * 토큰 기업의 업로드 이미지로 저장한다.
	 * @param files multipart {@code file} 파트들. 정확히 1개여야 한다
	 */
	public UploadedImage upload(AuthenticatedAccount account, List<MultipartFile> files) {
		UUID companyId = Ownership.requireCompany(account);
		MultipartFile file = singleFile(files);
		if (file.getSize() > this.maxBytes) {
			throw tooLarge();
		}

		long length = file.getSize();
		ImageFormat format = ImageFormat
			.detect(readHead(file, ImageFormat.HEAD_BYTES), readTail(file, length, ImageFormat.TAIL_BYTES), length)
			.orElseThrow(() -> new BusinessException(ErrorCode.UNSUPPORTED_IMAGE_TYPE,
					ErrorCode.UNSUPPORTED_IMAGE_TYPE.message(),
					Map.of("allowedTypes", ImageFormat.ALLOWED_MIME_TYPES)));

		UUID imageId = UUID.randomUUID();
		// 공개 URL에 기업 ID가 드러나지 않도록 key에는 이미지 ID만 넣는다. 소유 기업은 DB companyId로 안다.
		String storageKey = KEY_PREFIX + imageId + "." + format.extension();
		try {
			this.storage.put(storageKey, file, length, format.mimeType());
		}
		catch (ImageStorageException ex) {
			logger.error("Product image upload to storage failed: key={}", storageKey, ex);
			deleteQuietly(storageKey, ex);
			throw new BusinessException(ErrorCode.UPLOAD_FAILED);
		}

		ProductImage saved;
		try {
			saved = this.images.saveAndFlush(
					ProductImage.upload(imageId, companyId, storageKey, format.mimeType(), Math.toIntExact(length)));
		}
		catch (RuntimeException ex) {
			deleteQuietly(storageKey, ex);
			throw ex;
		}
		return new UploadedImage(saved, this.storage.publicUrl(storageKey));
	}

	/**
	 * multipart 한도를 넘었을 때도 같은 응답을 쓰도록 컨트롤러가 부른다.
	 */
	public BusinessException tooLarge() {
		return new BusinessException(ErrorCode.IMAGE_TOO_LARGE,
				"이미지는 최대 " + readable(this.maxBytes) + "까지 올릴 수 있습니다.", Map.of("maxBytes", this.maxBytes));
	}

	private static MultipartFile singleFile(List<MultipartFile> files) {
		if (files == null || files.isEmpty()) {
			throw invalidFile("이미지 파일을 선택해 주세요.");
		}
		if (files.size() > 1) {
			throw invalidFile("이미지는 한 번에 1개만 올릴 수 있습니다.");
		}
		MultipartFile file = files.get(0);
		if (file.isEmpty()) {
			throw invalidFile("빈 파일은 올릴 수 없습니다.");
		}
		return file;
	}

	// 파일은 이미 서버(임시 파일)에 받아 둔 상태라 읽기 실패는 서버 오류(500)로 본다.
	private static byte[] readHead(MultipartFile file, int bytes) {
		try (InputStream in = file.getInputStream()) {
			return in.readNBytes(bytes);
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Failed to read uploaded image", ex);
		}
	}

	// 끝부분만 읽는다. 앞부분은 건너뛰어(skip) 메모리에 올리지 않는다.
	private static byte[] readTail(MultipartFile file, long length, int bytes) {
		try (InputStream in = file.getInputStream()) {
			in.skipNBytes(Math.max(0, length - bytes));
			return in.readNBytes(bytes);
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Failed to read uploaded image", ex);
		}
	}

	// 업로드·DB 저장이 실패하면 저장소에 파일이 고아로 남지 않게 지운다. 지우지 못해도 원래 오류를 응답한다.
	private void deleteQuietly(String storageKey, RuntimeException original) {
		try {
			this.storage.delete(storageKey);
		}
		catch (RuntimeException deleteFailure) {
			original.addSuppressed(deleteFailure);
			logger.error("Failed to delete orphan product image after failure: key={}", storageKey, deleteFailure);
		}
	}

	private static BusinessException invalidFile(String reason) {
		return new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
				Map.of("fields", List.of(Map.of("field", FILE_PART, "reason", reason))));
	}

	// 5242880 → 5MB, 65536 → 64KB. 나누어떨어지지 않으면 바이트로 쓴다.
	private static String readable(long bytes) {
		if (bytes % DataSize.ofMegabytes(1).toBytes() == 0) {
			return (bytes / DataSize.ofMegabytes(1).toBytes()) + "MB";
		}
		if (bytes % DataSize.ofKilobytes(1).toBytes() == 0) {
			return (bytes / DataSize.ofKilobytes(1).toBytes()) + "KB";
		}
		return bytes + "바이트";
	}

	public record UploadedImage(ProductImage image, String url) {
	}

}
