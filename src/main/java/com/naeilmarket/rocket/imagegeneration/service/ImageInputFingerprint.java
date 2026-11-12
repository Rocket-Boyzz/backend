package com.naeilmarket.rocket.imagegeneration.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import com.naeilmarket.rocket.productdraft.service.ProductInputRules;

/**
 * 대표 이미지 생성의 입력 지문(ROC-303, ai ADR 2026-11-12 대표 이미지 생성 §3). 마지막 완료된 시도와 지문이 같으면 다시 만들 수 없다.
 *
 * <p>
 * 지문 = 아래 값을 정규화한 JSON의 SHA-256(소문자 hex).
 * <ul>
 * <li>{@code name}·{@code keyFeatures}: 앞뒤 공백을 지우고 안쪽 연속 공백(탭·줄바꿈 포함)은 하나로</li>
 * <li>{@code categoryId}</li>
 * <li>{@code keywords}: 정리(앞뒤 공백·빈 값 제거) 뒤 정렬</li>
 * </ul>
 * JSON은 키 순서가 고정(name, keyFeatures, categoryId, keywords)이다. 값을 JSON으로 이스케이프하므로 값 안의 따옴표가 다른 필드와 섞이지 않는다.
 */
public final class ImageInputFingerprint {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private ImageInputFingerprint() {
	}

	/** 지문의 원본이 되는 정규화 JSON. */
	public static String canonicalJson(String name, String keyFeatures, int categoryId, List<String> keywords) {
		ObjectNode node = JSON.createObjectNode();
		node.put("name", normalizeText(name));
		node.put("keyFeatures", normalizeText(keyFeatures));
		node.put("categoryId", categoryId);
		ArrayNode sorted = node.putArray("keywords");
		List<String> cleaned = new ArrayList<>(ProductInputRules.cleanKeywords(keywords));
		Collections.sort(cleaned);
		cleaned.forEach(sorted::add);
		return JSON.writeValueAsString(node);
	}

	/** 입력 지문(SHA-256, 소문자 hex 64자). */
	public static String hash(String name, String keyFeatures, int categoryId, List<String> keywords) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256")
				.digest(canonicalJson(name, keyFeatures, categoryId, keywords).getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		}
		catch (NoSuchAlgorithmException ex) {
			// 모든 Java 플랫폼이 SHA-256을 지원한다.
			throw new IllegalStateException(ex);
		}
	}

	/** 앞뒤 공백을 지우고 안쪽 연속 공백(유니코드 공백 포함)을 하나로 한다. */
	static String normalizeText(String text) {
		return text.replaceAll("(?U)\\s+", " ").strip();
	}

}
