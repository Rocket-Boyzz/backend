package com.naeilmarket.rocket.productimage.service;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * 받는 이미지 형식(ADR-020, 잠정): JPEG·PNG·WebP. 요청의 Content-Type과 파일 이름 확장자는 클라이언트가 마음대로 정할 수
 * 있어 쓰지 않고, 파일 앞부분({@link #HEAD_BYTES})·끝부분({@link #TAIL_BYTES})·길이로만 판정한다.
 *
 * <p>
 * 매직 바이트에 더해 형식별 최소 구조를 본다. 앞부분만 이미지처럼 꾸미고 뒤에 HTML 등을 붙인 파일을 거르기 위해서다. 완전한
 * 디코딩은 아니어서 중간 내용이 깨진 파일은 통과할 수 있다(ADR 2026-10-29-product-image-upload "확인 필요").
 */
public enum ImageFormat {

	/**
	 * SOI {@code FF D8} 다음에 둘째 마커 {@code FF xx}(xx = C0~FE)가 오고, 파일이 EOI {@code FF D9}로 끝난다.
	 */
	JPEG("image/jpeg", "jpg") {
		@Override
		boolean matches(byte[] head, byte[] tail, long length) {
			return startsWith(head, 0, 0xFF, 0xD8, 0xFF) && head.length > 3 && (head[3] & 0xFF) >= 0xC0
					&& (head[3] & 0xFF) <= 0xFE && endsWith(tail, 0xFF, 0xD9);
		}
	},
	/**
	 * 서명 {@code 89 50 4E 47 0D 0A 1A 0A}, 첫 청크가 IHDR(오프셋 12), 마지막 청크가 IEND(길이 0, CRC 고정)다.
	 */
	PNG("image/png", "png") {
		@Override
		boolean matches(byte[] head, byte[] tail, long length) {
			return startsWith(head, 0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
					&& startsWith(head, 12, 'I', 'H', 'D', 'R')
					&& endsWith(tail, 0x00, 0x00, 0x00, 0x00, 'I', 'E', 'N', 'D', 0xAE, 0x42, 0x60, 0x82);
		}
	},
	/**
	 * {@code RIFF} + 길이(리틀 엔디언, = 파일 길이 − 8) + {@code WEBP}, 첫 청크(오프셋 12)가 {@code VP8 }·{@code VP8L}·
	 * {@code VP8X} 중 하나다.
	 */
	WEBP("image/webp", "webp") {
		@Override
		boolean matches(byte[] head, byte[] tail, long length) {
			return startsWith(head, 0, 'R', 'I', 'F', 'F') && startsWith(head, 8, 'W', 'E', 'B', 'P')
					&& head.length >= 16 && riffSize(head) == length - 8
					&& (startsWith(head, 12, 'V', 'P', '8', ' ') || startsWith(head, 12, 'V', 'P', '8', 'L')
							|| startsWith(head, 12, 'V', 'P', '8', 'X'));
		}
	};

	/** 판정에 필요한 앞부분 길이(WebP 첫 청크 이름까지). */
	public static final int HEAD_BYTES = 16;

	/** 판정에 필요한 끝부분 길이(PNG IEND 청크). */
	static final int TAIL_BYTES = 12;

	/** 허용 형식(오류 응답 details.allowedTypes). */
	static final List<String> ALLOWED_MIME_TYPES = Arrays.stream(values()).map(ImageFormat::mimeType).toList();

	private final String mimeType;

	private final String extension;

	ImageFormat(String mimeType, String extension) {
		this.mimeType = mimeType;
		this.extension = extension;
	}

	public String mimeType() {
		return this.mimeType;
	}

	/** storageKey의 확장자. 파일 이름이 아니라 판정한 형식으로 정한다. */
	public String extension() {
		return this.extension;
	}

	abstract boolean matches(byte[] head, byte[] tail, long length);

	/**
	 * 형식을 판정한다. 허용 형식이 아니거나 최소 구조가 맞지 않으면 비어 있다.
	 * @param head 파일 앞 최대 {@link #HEAD_BYTES}바이트(파일이 짧으면 그만큼)
	 * @param tail 파일 끝 최대 {@link #TAIL_BYTES}바이트(파일이 짧으면 그만큼)
	 * @param length 파일 전체 길이
	 */
	static Optional<ImageFormat> detect(byte[] head, byte[] tail, long length) {
		return Arrays.stream(values()).filter((format) -> format.matches(head, tail, length)).findFirst();
	}

	/**
	 * 이미 메모리에 있는 전체 내용을 같은 규칙으로 판정한다. 파일을 스트림으로 받는 업로드와 달리 AI 서버가 base64로 보낸 생성 이미지처럼
	 * 내용이 전부 메모리에 있을 때 쓴다(ROC-303).
	 */
	public static Optional<ImageFormat> detect(byte[] content) {
		byte[] head = Arrays.copyOf(content, Math.min(content.length, HEAD_BYTES));
		byte[] tail = Arrays.copyOfRange(content, Math.max(0, content.length - TAIL_BYTES), content.length);
		return detect(head, tail, content.length);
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

	private static boolean endsWith(byte[] content, int... expected) {
		return content.length >= expected.length && startsWith(content, content.length - expected.length, expected);
	}

	// RIFF 헤더의 길이 필드(오프셋 4, 부호 없는 32비트 리틀 엔디언)
	private static long riffSize(byte[] head) {
		return (head[4] & 0xFFL) | (head[5] & 0xFFL) << 8 | (head[6] & 0xFFL) << 16 | (head[7] & 0xFFL) << 24;
	}

}
