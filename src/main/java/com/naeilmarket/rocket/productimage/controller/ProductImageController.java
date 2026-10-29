package com.naeilmarket.rocket.productimage.controller;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.productimage.entity.ProductImage;
import com.naeilmarket.rocket.productimage.service.ProductImageService;
import com.naeilmarket.rocket.productimage.service.ProductImageService.UploadedImage;

/**
 * 대표 이미지 업로드 API(API 명세서 §6). 기업만 부른다(경로 규칙 {@code /product-images/**}).
 *
 * <p>
 * multipart는 늦게 해석한다({@code spring.servlet.multipart.resolve-lazily=true}). 그래서 Spring multipart 한도를 넘은 요청의
 * 오류({@link MaxUploadSizeExceededException})가 이 메서드 안에서 나고, 여기서 명세 코드 IMAGE_TOO_LARGE로 바꾼다. 공통 처리에
 * 맡기면 413 → 400 INVALID_INPUT이 된다(ADR 2026-10-28-unlisted-http-status).
 */
@RestController
@RequestMapping("/api/v1/product-images")
public class ProductImageController {

	private final ProductImageService service;

	public ProductImageController(ProductImageService service) {
		this.service = service;
	}

	// multipart/form-data가 아니면 415 UNSUPPORTED_MEDIA_TYPE이다.
	@PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	public ResponseEntity<ProductImageResponse> upload(MultipartHttpServletRequest request,
			@AuthenticationPrincipal AuthenticatedAccount account) {
		UploadedImage uploaded = this.service.upload(account, fileParts(request));
		return ResponseEntity.status(HttpStatus.CREATED).body(ProductImageResponse.from(uploaded));
	}

	// 여기서 처음 multipart 본문을 읽는다.
	private List<MultipartFile> fileParts(MultipartHttpServletRequest request) {
		try {
			return request.getFiles(ProductImageService.FILE_PART);
		}
		catch (MaxUploadSizeExceededException ex) {
			throw this.service.tooLarge();
		}
		catch (MultipartException ex) {
			// 경계(boundary)가 없거나 깨진 본문 등. 사용자가 고칠 수 있는 입력 오류로 본다.
			throw new BusinessException(ErrorCode.INVALID_INPUT);
		}
	}

	public record ProductImageResponse(UUID id, String imageType, String mimeType, int byteSize, String url,
			Instant createdAt) {

		static ProductImageResponse from(UploadedImage uploaded) {
			ProductImage image = uploaded.image();
			return new ProductImageResponse(image.getId(), image.getImageType(), image.getMimeType(),
					image.getByteSize(), uploaded.url(), image.getCreatedAt());
		}

	}

}
