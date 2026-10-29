package com.naeilmarket.rocket.productdraft.dto;

import java.util.UUID;

import com.naeilmarket.rocket.productdraft.service.ProductReviewService.ImageInfo;

public record ImageResponse(UUID id, String mimeType, int byteSize) {

	static ImageResponse from(ImageInfo image) {
		return new ImageResponse(image.id(), image.mimeType(), image.byteSize());
	}

}
