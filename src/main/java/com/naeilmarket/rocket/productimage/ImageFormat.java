package com.naeilmarket.rocket.productimage;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * 받는 이미지 형식(ADR-020, 잠정): JPEG·PNG·WebP. 형식은 파일 앞부분의 매직 바이트로만 판정한다. 요청의 Content-Type과
 * 파일 이름 확장자는 클라이언트가 마음대로 정할 수 있어 쓰지 않는다.
 */
enum ImageFormat {

	JPEG("image/jpeg", "jpg") {
		// FF D8 FF
		@Override
		boolean matches(byte[] head) {
			return startsWith(head, 0, 0xFF, 0xD8, 0xFF);
		}
	},
	PNG("image/png", "png") {
		// 89 50 4E 47 0D 0A 1A 0A
		@Override
		boolean matches(byte[] head) {
			return startsWith(head, 0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A);
		}
	},
	WEBP("image/webp", "webp") {
		// "RIFF" + 길이 4바이트 + "WEBP"
		@Override
		boolean matches(byte[] head) {
			return startsWith(head, 0, 'R', 'I', 'F', 'F') && startsWith(head, 8, 'W', 'E', 'B', 'P');
		}
	};

	/** 허용 형식(오류 응답 details.allowedTypes). */
	static final List<String> ALLOWED_MIME_TYPES = Arrays.stream(values()).map(ImageFormat::mimeType).toList();

	private final String mimeType;

	private final String extension;

	ImageFormat(String mimeType, String extension) {
		this.mimeType = mimeType;
		this.extension = extension;
	}

	String mimeType() {
		return this.mimeType;
	}

	/** storageKey의 확장자. 파일 이름이 아니라 판정한 형식으로 정한다. */
	String extension() {
		return this.extension;
	}

	abstract boolean matches(byte[] head);

	/**
	 * 파일 내용으로 형식을 판정한다. 허용 형식이 아니면 비어 있다.
	 */
	static Optional<ImageFormat> detect(byte[] content) {
		return Arrays.stream(values()).filter((format) -> format.matches(content)).findFirst();
	}

	private static boolean startsWith(byte[] content, int offset, int... expected) {
		if (content.length < offset + expected.length) {
			return false;
		}
		for (int i = 0; i < expected.length; i++) {
			if ((content[offset + i] & 0xFF) != expected[i]) {
				return false;
			}
		}
		return true;
	}

}
