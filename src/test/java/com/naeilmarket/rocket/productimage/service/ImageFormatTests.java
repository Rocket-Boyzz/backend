package com.naeilmarket.rocket.productimage.service;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.naeilmarket.rocket.productimage.TestImages;

import static org.assertj.core.api.Assertions.assertThat;

class ImageFormatTests {

	@Test
	@DisplayName("실제 JPEG·PNG·WebP 파일과 크기를 맞춘 PNG를 판정한다")
	void detectsValidImages() {
		for (ImageFormat format : ImageFormat.values()) {
			assertThat(detect(TestImages.of(format))).contains(format);
		}
		assertThat(detect(TestImages.png(4096))).contains(ImageFormat.PNG);
	}

	@Test
	@DisplayName("매직 바이트만 맞고 끝이 HTML이면 거부한다")
	void rejectsHtmlTail() {
		for (ImageFormat format : ImageFormat.values()) {
			assertThat(detect(TestImages.withHtmlTail(format))).as(format.name()).isEmpty();
		}
	}

	@Test
	@DisplayName("JPEG: 둘째 마커가 FF xx가 아니거나 FF D9로 끝나지 않으면 거부한다")
	void jpegStructure() {
		byte[] jpeg = TestImages.of(ImageFormat.JPEG);

		byte[] badMarker = jpeg.clone();
		badMarker[3] = 0x00;
		assertThat(detect(badMarker)).isEmpty();
		assertThat(detect(Arrays.copyOf(jpeg, jpeg.length - 2))).isEmpty();
	}

	@Test
	@DisplayName("PNG: 첫 청크가 IHDR가 아니거나 IEND 청크로 끝나지 않으면 거부한다")
	void pngStructure() {
		byte[] png = TestImages.of(ImageFormat.PNG);

		byte[] noIhdr = png.clone();
		noIhdr[12] = 'X';
		assertThat(detect(noIhdr)).isEmpty();
		assertThat(detect(Arrays.copyOf(png, png.length - 1))).isEmpty();
	}

	@Test
	@DisplayName("WebP: RIFF 길이가 파일 길이 − 8이 아니거나 첫 청크가 VP8·VP8L·VP8X가 아니면 거부한다")
	void webpStructure() {
		byte[] webp = TestImages.of(ImageFormat.WEBP);

		assertThat(detect(Arrays.copyOf(webp, webp.length + 2))).isEmpty();
		byte[] otherChunk = webp.clone();
		otherChunk[15] = 'Q';
		assertThat(detect(otherChunk)).isEmpty();
		for (String chunk : new String[] { "VP8 ", "VP8X" }) {
			byte[] variant = webp.clone();
			System.arraycopy(chunk.getBytes(StandardCharsets.US_ASCII), 0, variant, 12, 4);
			assertThat(detect(variant)).contains(ImageFormat.WEBP);
		}
	}

	@Test
	@DisplayName("GIF·텍스트·RIFF 다른 형식(WAVE)·빈 파일은 허용 형식이 아니다")
	void rejectsOtherContent() {
		assertThat(detect(Arrays.copyOf("GIF89a".getBytes(StandardCharsets.US_ASCII), 64))).isEmpty();
		assertThat(detect("hello world, not an image".getBytes(StandardCharsets.US_ASCII))).isEmpty();
		byte[] wave = TestImages.of(ImageFormat.WEBP);
		System.arraycopy("WAVE".getBytes(StandardCharsets.US_ASCII), 0, wave, 8, 4);
		assertThat(detect(wave)).isEmpty();
		assertThat(detect(new byte[0])).isEmpty();
	}

	@Test
	@DisplayName("허용 형식 안내 목록은 image/jpeg, image/png, image/webp다")
	void allowedTypes() {
		assertThat(ImageFormat.ALLOWED_MIME_TYPES).containsExactly("image/jpeg", "image/png", "image/webp");
	}

	@Test
	@DisplayName("ROC-303: 이미 메모리에 있는 전체 바이트(AI 생성 이미지)도 같은 규칙으로 판정하는 공개 메서드가 있다")
	void detectsWholeByteArray() {
		for (ImageFormat format : ImageFormat.values()) {
			assertThat(ImageFormat.detect(TestImages.of(format))).contains(format);
			assertThat(ImageFormat.detect(TestImages.withHtmlTail(format))).as(format.name()).isEmpty();
		}
		assertThat(ImageFormat.detect(new byte[0])).isEmpty();
		assertThat(ImageFormat.detect(new byte[] { 1, 2, 3 })).isEmpty();
		assertThat(ImageFormat.detect(TestImages.png(4096))).contains(ImageFormat.PNG);
	}

	@Test
	@DisplayName("ROC-303: 크기를 맞춘 테스트용 WebP(JUNK 청크로 채움)도 WebP로 판정한다")
	void sizedWebpIsValid() {
		byte[] webp = TestImages.webp(2 * 1024 * 1024);

		assertThat(webp).hasSize(2 * 1024 * 1024);
		assertThat(ImageFormat.detect(webp)).contains(ImageFormat.WEBP);
		assertThat(detect(webp)).contains(ImageFormat.WEBP);
	}

	// 서비스와 같이 앞·끝부분만 넘긴다.
	private static Optional<ImageFormat> detect(byte[] file) {
		byte[] head = Arrays.copyOf(file, Math.min(file.length, ImageFormat.HEAD_BYTES));
		byte[] tail = Arrays.copyOfRange(file, Math.max(0, file.length - ImageFormat.TAIL_BYTES), file.length);
		return ImageFormat.detect(head, tail, file.length);
	}

}
