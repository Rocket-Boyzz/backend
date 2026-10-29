package com.naeilmarket.rocket.productimage;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ImageFormatTests {

	@Test
	@DisplayName("매직 바이트로 JPEG·PNG·WebP를 판정한다")
	void detectsAllowedFormats() {
		for (ImageFormat format : ImageFormat.values()) {
			assertThat(ImageFormat.detect(ProductImageApiTests.image(format, 16))).contains(format);
		}
	}

	@Test
	@DisplayName("GIF·텍스트·RIFF 다른 형식(WAVE)·앞부분만 맞는 짧은 파일은 허용 형식이 아니다")
	void rejectsOtherContent() {
		assertThat(ImageFormat.detect("GIF89a......".getBytes(StandardCharsets.US_ASCII))).isEmpty();
		assertThat(ImageFormat.detect("hello world!".getBytes(StandardCharsets.US_ASCII))).isEmpty();
		assertThat(ImageFormat.detect("RIFF\0\0\0\0WAVEfmt ".getBytes(StandardCharsets.US_ASCII))).isEmpty();
		assertThat(ImageFormat.detect(new byte[] { (byte) 0xFF, (byte) 0xD8 })).isEmpty();
		assertThat(ImageFormat.detect(new byte[] { (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A })).isEmpty();
		assertThat(ImageFormat.detect("RIFF\0\0\0\0WEB".getBytes(StandardCharsets.US_ASCII))).isEmpty();
		assertThat(ImageFormat.detect(new byte[0])).isEmpty();
	}

	@Test
	@DisplayName("허용 형식 안내 목록은 image/jpeg, image/png, image/webp다")
	void allowedTypes() {
		assertThat(ImageFormat.ALLOWED_MIME_TYPES).containsExactly("image/jpeg", "image/png", "image/webp");
	}

}
