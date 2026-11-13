package com.naeilmarket.rocket.imagegeneration.service;

import java.time.Clock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.util.unit.DataSize;

import com.naeilmarket.rocket.ai.client.AiServerClient;
import com.naeilmarket.rocket.productimage.config.ProductImageProperties;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-303: {@link ImageDraftResultHandler#maxResponseBytes()}는 {@code rocket.product-image.max-bytes}가 커도(int 범위 끝까지 허용) 예외를
 * 던지지 않는다. 던지면 작업 조회마다 500이 된다.
 */
class ImageDraftResultHandlerLimitTests {

	@Test
	@DisplayName("ROC-303: 기본 최대 크기(5MB)의 응답 상한은 5MB의 base64 길이 + 64KiB다")
	void limitForDefaultMaxBytes() {
		long expected = (5L * 1024 * 1024 + 2) / 3 * 4 + 64 * 1024;

		assertThat(handler(DataSize.ofMegabytes(5)).maxResponseBytes()).isEqualTo(expected);
		assertThat(handler(DataSize.ofMegabytes(5)).maxResponseBytes()).isGreaterThan(AiServerClient.DEFAULT_MAX_RESPONSE_BYTES);
	}

	@Test
	@DisplayName("ROC-303: max-bytes가 int 최대(허용되는 가장 큰 값)여도 응답 상한을 구하다 예외가 나지 않고 int 안으로 줄인다")
	void hugeMaxBytesDoesNotOverflow() {
		int limit = handler(DataSize.ofBytes(Integer.MAX_VALUE)).maxResponseBytes();

		assertThat(limit).isPositive().isGreaterThan(AiServerClient.DEFAULT_MAX_RESPONSE_BYTES);
		assertThat(handler(DataSize.ofBytes(1)).maxResponseBytes()).isEqualTo(4 + 64 * 1024);
	}

	@Test
	@DisplayName("ROC-303: 작은 max-bytes(1MB)는 base64 길이 + 여유로 기본 상한보다 크지 않을 수 있다")
	void smallMaxBytes() {
		assertThat(handler(DataSize.ofMegabytes(1)).maxResponseBytes()).isEqualTo((1024 * 1024 + 2) / 3 * 4 + 64 * 1024);
	}

	private static ImageDraftResultHandler handler(DataSize maxBytes) {
		return new ImageDraftResultHandler(null, null, null, null, null, JsonMapper.builder().build(), Clock.systemUTC(),
				new ProductImageProperties(maxBytes));
	}

}
