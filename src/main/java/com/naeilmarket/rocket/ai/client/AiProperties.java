package com.naeilmarket.rocket.ai.client;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Locale;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * AI 서버 호출 설정({@code rocket.ai.*}, docs/adr/2026-11-04-ai-server-client.md).
 *
 * <p>주소와 서비스 토큰은 코드에 쓰지 않고 환경변수 {@code AI_BASE_URL}·{@code AI_SERVICE_TOKEN}으로 받는다(공통 ADR-018·034).
 * 둘 다 비어 있어도 애플리케이션은 기동한다. 주소가 비어 있으면 AI 호출 때만 503 {@code AI_UNAVAILABLE}로 실패하고,
 * 토큰이 비어 있으면 {@code Authorization} 헤더를 보내지 않는다. 토큰 값은 이 객체의 문자열 표현·오류 메시지에 넣지 않는다.
 *
 * @param baseUrl AI 서버 주소(예: {@code http://ai.internal:8000}). API 경로 접두어 {@code /ai/v1}은 포함하지 않는다
 * ({@code /ai/v1}로 끝나면 기동하지 않는다. 프록시 접두 경로 {@code /gateway} 등은 허용). userinfo·query·fragment가 있으면
 * 기동하지 않는다. 앞뒤 공백과 끝의 {@code /}는 지운다. 비어 있으면 AI를 쓰지 않는 환경이다
 * @param serviceToken 서비스 간 인증 토큰(방식 미정, 명세서 예시는 Bearer). 서버에만 둔다
 * @param connectTimeout 연결 제한 시간
 * @param readTimeout 요청을 보낸 뒤 응답(헤더·본문)을 모두 받기까지의 제한 시간. 넘으면 504 {@code AI_TIMEOUT}
 */
@ConfigurationProperties(prefix = "rocket.ai")
public record AiProperties(@DefaultValue("") String baseUrl, @DefaultValue("") String serviceToken,
		@DefaultValue("3s") Duration connectTimeout, @DefaultValue("5s") Duration readTimeout) {

	private static final String ABSOLUTE_URL_MESSAGE = "rocket.ai.base-url must be an absolute http(s) URL such as http://host:8000";

	public AiProperties {
		requirePositive(connectTimeout, "rocket.ai.connect-timeout");
		requirePositive(readTimeout, "rocket.ai.read-timeout");
		baseUrl = normalizeBaseUrl(baseUrl);
		serviceToken = (serviceToken != null) ? serviceToken.strip() : "";
		if (!serviceToken.isEmpty() && !isHeaderSafe(serviceToken)) {
			// 값이 어떤 모양인지 짐작할 수 있는 내용은 메시지에 넣지 않는다.
			throw new IllegalStateException("rocket.ai.service-token must not contain whitespace or control characters");
		}
	}

	/**
	 * 주소가 설정돼 있는지. 비어 있으면 AI 호출은 연결을 시도하지 않고 503으로 실패한다.
	 */
	public boolean isBaseUrlConfigured() {
		return !this.baseUrl.isEmpty();
	}

	/**
	 * 서비스 토큰이 설정돼 있는지. 없으면 {@code Authorization} 헤더를 보내지 않는다.
	 */
	public boolean hasServiceToken() {
		return !this.serviceToken.isEmpty();
	}

	/**
	 * 주소 원문은 메시지에 넣지 않는다(userinfo 등 자격증명이 로그에 남지 않게). 어떤 규칙을 어겼는지만 알린다.
	 */
	private static String normalizeBaseUrl(String value) {
		if (value == null || value.isBlank()) {
			return "";
		}
		String normalized = value.strip();
		while (normalized.endsWith("/")) {
			normalized = normalized.substring(0, normalized.length() - 1);
		}
		URI uri;
		try {
			uri = new URI(normalized);
		}
		catch (URISyntaxException ex) {
			throw new IllegalStateException(ABSOLUTE_URL_MESSAGE);
		}
		String scheme = (uri.getScheme() != null) ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
		if ((!scheme.equals("http") && !scheme.equals("https")) || uri.getHost() == null) {
			throw new IllegalStateException(ABSOLUTE_URL_MESSAGE);
		}
		if (uri.getRawUserInfo() != null || normalized.contains("@") || normalized.contains("?")
				|| normalized.contains("#")) {
			throw new IllegalStateException(
					"rocket.ai.base-url must not contain user info, query or fragment (the value is not shown)");
		}
		String path = (uri.getRawPath() != null) ? uri.getRawPath().toLowerCase(Locale.ROOT) : "";
		if (path.endsWith(AiServerClient.API_PREFIX)) {
			throw new IllegalStateException(
					"AI_BASE_URL에는 서버 주소만 쓴다. /ai/v1은 코드가 붙인다(rocket.ai.base-url must not end with /ai/v1)");
		}
		return normalized;
	}

	private static void requirePositive(Duration duration, String name) {
		if (duration == null || duration.isZero() || duration.isNegative()) {
			throw new IllegalStateException(name + " must be a positive duration");
		}
	}

	private static boolean isHeaderSafe(String value) {
		return value.chars().allMatch((ch) -> ch > 0x20 && ch < 0x7f);
	}

	// 설정 객체가 로그·오류 보고서에 찍혀도 서비스 토큰이 남지 않게 한다.
	@Override
	public String toString() {
		return "AiProperties[baseUrl=" + this.baseUrl + ", serviceToken=" + (hasServiceToken() ? "(set)" : "(none)")
				+ ", connectTimeout=" + this.connectTimeout + ", readTimeout=" + this.readTimeout + "]";
	}

}
