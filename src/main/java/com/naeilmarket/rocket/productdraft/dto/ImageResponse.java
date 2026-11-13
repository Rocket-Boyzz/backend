package com.naeilmarket.rocket.productdraft.dto;

import java.util.UUID;

import com.naeilmarket.rocket.productdraft.service.ProductReviewService.ImageInfo;

/**
 * 심사 상세의 대표 이미지. {@code url}은 업로드 응답({@code POST /product-images} 201)의 url과 같은 규칙이다(ROC-175).
 */
public record ImageResponse(UUID id, String mimeType, int byteSize, String url) {

	static ImageResponse from(ImageInfo image) {
		return new ImageResponse(image.id(), image.mimeType(), image.byteSize(), image.url());
	}

}
