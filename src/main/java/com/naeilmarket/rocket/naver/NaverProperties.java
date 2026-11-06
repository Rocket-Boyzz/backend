package com.naeilmarket.rocket.naver;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Locale;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 네이버 데이터랩 쇼핑인사이트·검색광고 호출 설정({@code rocket.naver.*}, ROC-195, docs/adr/2026-11-04-idea-analysis.md).
 *
 * <p>키는 코드에 쓰지 않고 환경변수로 받는다(공통 ADR-018). 데이터랩은 네이버 API Hub(네이버 클라우드)에서 발급한 {@code NAVER_DATALAB_CLIENT_ID}·{@code NAVER_DATALAB_CLIENT_SECRET}
 * (소비자 소셜 로그인의 {@code NAVER_CLIENT_*}와 다른 앱 키), 검색광고는 {@code NAVER_SEARCHAD_CUSTOMER_ID}·{@code NAVER_SEARCHAD_API_KEY}·
 * {@code NAVER_SEARCHAD_SECRET_KEY}(공통 ADR-025)다. <b>키가 비어 있어도 기동한다.</b> 데이터랩 키가 없으면 호출하지 않고 항목을
 * {@code failed}(AUTH)로, 검색광고 키가 하나라도 없으면 검색 수를 빈 목록으로 보낸다. 키 값은 문자열 표현·오류 메시지에 넣지 않는다.
 *
 * @param datalab 데이터랩 쇼핑인사이트
 * @param searchad 검색광고 키워드 도구
 * @param connectTimeout 연결 제한 시간
 * @param readTimeout 요청을 보낸 뒤 응답을 모두 받기까지의 제한 시간. 넘으면 그 요청의 항목은 {@code TIMEOUT}이다. 재시도하지 않는다
 * @param trendWeeks 조회 기간(주). 지난주 일요일로 끝나는 이 주 수만큼 조회한다
 */
@ConfigurationProperties(prefix = "rocket.naver")
public record NaverProperties(@DefaultValue Datalab datalab, @DefaultValue SearchAd searchad,
		@DefaultValue("3s") Duration connectTimeout, @DefaultValue("5s") Duration readTimeout,
		@DefaultValue("8") int trendWeeks) {

	public NaverProperties {
		requirePositive(connectTimeout, "rocket.naver.connect-timeout");
		requirePositive(readTimeout, "rocket.naver.read-timeout");
		if (trendWeeks < 1) {
			throw new IllegalStateException("rocket.naver.trend-weeks must be at least 1");
		}
		if (datalab == null || searchad == null) {
			throw new IllegalStateException("rocket.naver.datalab and rocket.naver.searchad must be set");
		}
	}

	/**
	 * @param baseUrl 데이터랩 서버 주소(경로 없이). 테스트만 가짜 서버로 바꾼다
	 * @param clientId 네이버 API Hub API Key ID({@code X-NCP-APIGW-API-KEY-ID}, ROC-226)
	 * @param clientSecret 네이버 API Hub API Key({@code X-NCP-APIGW-API-KEY})
	 * @param foodCategoryCode 요소 추이를 조회하는 쇼핑 분야 코드. 기본은 "식품"(50000006)
	 */
	public record Datalab(@DefaultValue("https://naverapihub.apigw.ntruss.com") String baseUrl,
			@DefaultValue("") String clientId,
			@DefaultValue("") String clientSecret, @DefaultValue("50000006") String foodCategoryCode) {

		public Datalab {
			baseUrl = normalizeBaseUrl(baseUrl, "rocket.naver.datalab.base-url");
			clientId = secret(clientId, "rocket.naver.datalab.client-id");
			clientSecret = secret(clientSecret, "rocket.naver.datalab.client-secret");
			foodCategoryCode = (foodCategoryCode != null) ? foodCategoryCode.strip() : "";
			if (foodCategoryCode.isEmpty()) {
				throw new IllegalStateException("rocket.naver.datalab.food-category-code must not be blank");
			}
		}

		/** Client ID·Secret이 모두 있는지. 없으면 호출하지 않고 항목을 AUTH 실패로 둔다. */
		public boolean isConfigured() {
			return !this.clientId.isEmpty() && !this.clientSecret.isEmpty();
		}

		// 키 값이 로그·오류 보고서에 남지 않게 한다.
		@Override
		public String toString() {
			return "Datalab[baseUrl=" + this.baseUrl + ", clientId=" + mask(this.clientId) + ", clientSecret="
					+ mask(this.clientSecret) + ", foodCategoryCode=" + this.foodCategoryCode + "]";
		}

	}

	/**
	 * @param baseUrl 검색광고 API 서버 주소(경로 없이). 테스트만 가짜 서버로 바꾼다
	 * @param customerId 광고주 ID({@code X-Customer})
	 * @param apiKey 액세스 라이선스({@code X-API-KEY})
	 * @param secretKey 비밀키. 서명({@code X-Signature})에만 쓰고 보내지 않는다
	 */
	public record SearchAd(@DefaultValue("https://api.searchad.naver.com") String baseUrl,
			@DefaultValue("") String customerId, @DefaultValue("") String apiKey, @DefaultValue("") String secretKey) {

		public SearchAd {
			baseUrl = normalizeBaseUrl(baseUrl, "rocket.naver.searchad.base-url");
			customerId = secret(customerId, "rocket.naver.searchad.customer-id");
			apiKey = secret(apiKey, "rocket.naver.searchad.api-key");
			secretKey = secret(secretKey, "rocket.naver.searchad.secret-key");
		}

		/** 세 값이 모두 있는지. 하나라도 없으면 검색광고를 부르지 않고 검색 수를 빈 목록으로 보낸다. */
		public boolean isConfigured() {
			return !this.customerId.isEmpty() && !this.apiKey.isEmpty() && !this.secretKey.isEmpty();
		}

		// 키 값이 로그·오류 보고서에 남지 않게 한다.
		@Override
		public String toString() {
			return "SearchAd[baseUrl=" + this.baseUrl + ", customerId=" + mask(this.customerId) + ", apiKey="
					+ mask(this.apiKey) + ", secretKey=" + mask(this.secretKey) + "]";
		}

	}

	/**
	 * 주소 원문은 메시지에 넣지 않는다(userinfo 등 자격증명이 로그에 남지 않게). {@code AiProperties}와 같은 규칙이다.
	 */
	private static String normalizeBaseUrl(String value, String name) {
		String normalized = (value != null) ? value.strip() : "";
		while (normalized.endsWith("/")) {
			normalized = normalized.substring(0, normalized.length() - 1);
		}
		URI uri;
		try {
			uri = new URI(normalized);
		}
		catch (URISyntaxException ex) {
			throw new IllegalStateException(name + " must be an absolute http(s) URL");
		}
		String scheme = (uri.getScheme() != null) ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
		if ((!scheme.equals("http") && !scheme.equals("https")) || uri.getHost() == null) {
			throw new IllegalStateException(name + " must be an absolute http(s) URL");
		}
		if (uri.getRawUserInfo() != null || normalized.contains("@") || normalized.contains("?")
				|| normalized.contains("#")) {
			throw new IllegalStateException(name + " must not contain user info, query or fragment (the value is not shown)");
		}
		return normalized;
	}

	private static String secret(String value, String name) {
		String stripped = (value != null) ? value.strip() : "";
		if (!stripped.chars().allMatch((ch) -> ch > 0x20 && ch < 0x7f)) {
			// 값이 어떤 모양인지 짐작할 수 있는 내용은 메시지에 넣지 않는다.
			throw new IllegalStateException(name + " must not contain whitespace or control characters");
		}
		return stripped;
	}

	private static String mask(String value) {
		return value.isEmpty() ? "(none)" : "(set)";
	}

	private static void requirePositive(Duration duration, String name) {
		if (duration == null || duration.isZero() || duration.isNegative()) {
			throw new IllegalStateException(name + " must be a positive duration");
		}
	}

}
