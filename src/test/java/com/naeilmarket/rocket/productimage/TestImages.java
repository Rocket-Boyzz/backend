package com.naeilmarket.rocket.productimage;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.zip.CRC32;

import javax.imageio.ImageIO;

import com.naeilmarket.rocket.productimage.service.ImageFormat;

/**
 * 테스트용 이미지. JPEG·PNG는 JDK ImageIO로 만든 실제 파일이고, WebP는 1×1 무손실(VP8L) 파일이다.
 */
public final class TestImages {

	/** 1×1 무손실 WebP: RIFF(길이 26) + WEBP + VP8L 청크(13바이트 + 짝수 맞춤 1바이트). */
	private static final byte[] WEBP_1X1 = HexFormat.of()
		.parseHex("524946461a000000574542505650384c0d0000002f00000010071011118888fe0700");

	private static final int PNG_IEND_CHUNK_BYTES = 12;

	private TestImages() {
	}

	public static byte[] of(ImageFormat format) {
		return switch (format) {
			case JPEG -> encode("jpg");
			case PNG -> encode("png");
			case WEBP -> WEBP_1X1.clone();
		};
	}

	/**
	 * 정확히 size바이트인 유효 구조 PNG. IEND 앞에 tEXt 청크(CRC 포함)를 넣어 크기를 맞춘다.
	 */
	public static byte[] png(int size) {
		byte[] png = of(ImageFormat.PNG);
		byte[] keyword = "Comment\0".getBytes(StandardCharsets.ISO_8859_1);
		int textLength = size - png.length - 12;
		if (textLength < keyword.length) {
			throw new IllegalArgumentException("size too small: " + size);
		}
		byte[] data = Arrays.copyOf(keyword, textLength);
		Arrays.fill(data, keyword.length, textLength, (byte) 'a');
		byte[] type = "tEXt".getBytes(StandardCharsets.ISO_8859_1);
		CRC32 crc = new CRC32();
		crc.update(type);
		crc.update(data);

		int split = png.length - PNG_IEND_CHUNK_BYTES;
		ByteBuffer out = ByteBuffer.allocate(size);
		out.put(png, 0, split).putInt(textLength).put(type).put(data).putInt((int) crc.getValue());
		out.put(png, split, PNG_IEND_CHUNK_BYTES);
		return out.array();
	}

	/**
	 * 형식의 앞부분(매직 바이트·첫 청크) 16바이트 뒤에 HTML을 붙인 파일. WebP는 RIFF 길이가 파일 길이와 맞지 않게 된다.
	 */
	public static byte[] withHtmlTail(ImageFormat format) {
		byte[] head = Arrays.copyOf(of(format), ImageFormat.HEAD_BYTES);
		byte[] html = "<html><script>alert(1)</script></html>".getBytes(StandardCharsets.US_ASCII);
		byte[] file = Arrays.copyOf(head, head.length + html.length);
		System.arraycopy(html, 0, file, head.length, html.length);
		return file;
	}

	private static byte[] encode(String formatName) {
		BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
		image.setRGB(0, 0, 0xFF8800);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try {
			if (!ImageIO.write(image, formatName, out)) {
				throw new IllegalStateException("No ImageIO writer for " + formatName);
			}
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		return out.toByteArray();
	}

}
