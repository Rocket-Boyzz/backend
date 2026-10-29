package com.naeilmarket.rocket.productimage.dto;

import java.time.Instant;
import java.util.UUID;

import com.naeilmarket.rocket.productimage.entity.ProductImage;
import com.naeilmarket.rocket.productimage.service.ProductImageService.UploadedImage;

public record ProductImageResponse(UUID id, String imageType, String mimeType, int byteSize, String url,
		Instant createdAt) {

	public static ProductImageResponse from(UploadedImage uploaded) {
		ProductImage image = uploaded.image();
		return new ProductImageResponse(image.getId(), image.getImageType(), image.getMimeType(),
				image.getByteSize(), uploaded.url(), image.getCreatedAt());
	}

}
