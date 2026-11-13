package com.naeilmarket.rocket.imagegeneration.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-303: 입력 지문 = name·keyFeatures(앞뒤 공백 제거, 안쪽 연속 공백은 하나로), categoryId, keywords(정리 후 정렬)를 정규화한 JSON의 SHA-256
 * (ai ADR 2026-11-12 대표 이미지 생성 §3).
 */
class ImageInputFingerprintTests {

	@Test
	@DisplayName("ROC-303: 정규화 JSON은 name·keyFeatures·categoryId·keywords 순서이고, 지문은 그 JSON의 SHA-256(소문자 hex)이다")
	void canonicalJsonAndHash() throws Exception {
		String json = ImageInputFingerprint.canonicalJson("  바삭   그래놀라 ", "귀리\t70%\n함유  ", 12, List.of("간식", "아침"));

		assertThat(json).isEqualTo(
				"{\"name\":\"바삭 그래놀라\",\"keyFeatures\":\"귀리 70% 함유\",\"categoryId\":12,\"keywords\":[\"간식\",\"아침\"]}");
		String expected = HexFormat.of()
			.formatHex(MessageDigest.getInstance("SHA-256").digest(json.getBytes(StandardCharsets.UTF_8)));
		assertThat(ImageInputFingerprint.hash("  바삭   그래놀라 ", "귀리\t70%\n함유  ", 12, List.of("간식", "아침")))
			.isEqualTo(expected)
			.hasSize(64)
			.matches("[0-9a-f]{64}");
	}

	@Test
	@DisplayName("ROC-303: 공백 차이(앞뒤·안쪽 연속)는 같은 지문이다")
	void whitespaceDifferencesAreIgnored() {
		String base = ImageInputFingerprint.hash("바삭 그래놀라", "귀리 70%", 3, List.of("간식"));

		assertThat(ImageInputFingerprint.hash("  바삭  그래놀라  ", "귀리   70% ", 3, List.of("간식"))).isEqualTo(base);
	}

	@Test
	@DisplayName("ROC-303: 키워드는 앞뒤 공백·빈 값을 정리하고 정렬한 뒤 비교하므로 순서·빈 값 차이는 같은 지문이다")
	void keywordsAreCleanedAndSorted() {
		String base = ImageInputFingerprint.hash("그래놀라", "귀리", 3, List.of("간식", "아침"));

		assertThat(ImageInputFingerprint.hash("그래놀라", "귀리", 3, List.of("아침", " 간식 ", "", "  "))).isEqualTo(base);
		assertThat(ImageInputFingerprint.canonicalJson("그래놀라", "귀리", 3, List.of("b", " a ", "")))
			.endsWith("[\"a\",\"b\"]}");
	}

	@Test
	@DisplayName("ROC-303: 키워드가 없거나 null이면 빈 목록과 같은 지문이다")
	void noKeywords() {
		assertThat(ImageInputFingerprint.hash("그래놀라", "귀리", 3, null))
			.isEqualTo(ImageInputFingerprint.hash("그래놀라", "귀리", 3, List.of()));
		assertThat(ImageInputFingerprint.canonicalJson("그래놀라", "귀리", 3, null)).endsWith("\"keywords\":[]}");
	}

	@Test
	@DisplayName("ROC-303: 상품명·특징·카테고리·키워드 중 하나라도 실제로 바뀌면 다른 지문이다")
	void realChangesGiveDifferentHashes() {
		String base = ImageInputFingerprint.hash("그래놀라", "귀리", 3, List.of("간식"));

		assertThat(ImageInputFingerprint.hash("그래놀라바", "귀리", 3, List.of("간식"))).isNotEqualTo(base);
		assertThat(ImageInputFingerprint.hash("그래놀라", "귀리 70%", 3, List.of("간식"))).isNotEqualTo(base);
		assertThat(ImageInputFingerprint.hash("그래놀라", "귀리", 4, List.of("간식"))).isNotEqualTo(base);
		assertThat(ImageInputFingerprint.hash("그래놀라", "귀리", 3, List.of("간식", "아침"))).isNotEqualTo(base);
		assertThat(ImageInputFingerprint.hash("그래놀라", "귀리", 3, List.of())).isNotEqualTo(base);
	}

	@Test
	@DisplayName("ROC-303: 이름 안 큰따옴표·역슬래시는 JSON으로 이스케이프돼 다른 필드 값과 섞이지 않는다")
	void specialCharactersAreEscaped() {
		assertThat(ImageInputFingerprint.canonicalJson("\"a\\b\"", "x", 1, List.of()))
			.isEqualTo("{\"name\":\"\\\"a\\\\b\\\"\",\"keyFeatures\":\"x\",\"categoryId\":1,\"keywords\":[]}");
	}

}
