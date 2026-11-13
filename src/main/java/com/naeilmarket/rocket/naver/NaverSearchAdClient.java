package com.naeilmarket.rocket.naver;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import tools.jackson.databind.JsonNode;

import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 네이버 검색광고 키워드 도구 클라이언트({@code GET /keywordstool?hintKeywords=…&showDetail=1}, ROC-195, 공통 ADR-025). 키워드의 지난 30일
 * PC·모바일 검색 수를 조회한다.
 *
 * <ul>
 * <li>헤더: {@code X-Timestamp}(밀리초), {@code X-API-KEY}, {@code X-Customer}, {@code X-Signature} =
 * Base64(HMAC-SHA256(비밀키, "{timestamp}.GET./keywordstool")). 비밀키는 서명에만 쓰고 보내지 않는다.</li>
 * <li>한 요청에 힌트 키워드 최대 5개({@link #MAX_HINTS}). 공백·쉼표는 빼고({@link #normalizeHint}), 값은 URI 변수로 엄격하게 인코딩한다.
 * 한글·영문·숫자 밖의 문자가 남는 낱말은 부르는 쪽이 보내지 않는다({@link #isSupportedHint}).</li>
 * <li>키 셋 중 하나라도 없으면 부르지 않는다({@link #isConfigured()}). 재시도하지 않는다. 검색어·키는 로그에 남기지 않는다.</li>
 * </ul>
 */
@Component
public class NaverSearchAdClient {

	/** 키워드 도구 한 요청의 최대 힌트 키워드 수(네이버 API 제한). */
	public static final int MAX_HINTS = 5;

	/** 검색 수가 적을 때 네이버가 숫자 대신 주는 값. AI 트렌드 입력도 이 문자열 그대로 받는다(ai#72 {@code UNDER_TEN}). */
	public static final String UNDER_TEN = "< 10";

	static final String KEYWORDS_TOOL_PATH = "/keywordstool";

	/** 힌트에서 뺄 문자: 공백과 힌트 구분자(쉼표). */
	private static final Pattern HINT_REMOVED_CHARS = Pattern.compile("[\\s,]+");

	/** 검색광고에 보내는 힌트에 남아도 되는 문자. */
	private static final Pattern SUPPORTED_HINT = Pattern.compile("[가-힣A-Za-z0-9]+");

	private static final String API = "keywordstool";

	private static final String HMAC = "HmacSHA256";

	private final NaverProperties.SearchAd settings;

	private final NaverHttp http;

	private final Clock clock;

	public NaverSearchAdClient(NaverProperties properties, Clock clock) {
		this.settings = properties.searchad();
		this.http = new NaverHttp(properties);
		this.clock = clock;
	}

	/** 키 셋(광고주 ID·액세스 라이선스·비밀키)이 모두 설정됐는지. */
	public boolean isConfigured() {
		return this.settings.isConfigured();
	}

	/**
	 * 힌트 키워드와 연관 키워드의 월간 검색 수. 네이버는 힌트 키워드 자신도 연관 키워드로 돌려준다(공백이 빠지고 영문은 대문자일 수 있다).
	 * @param hints 1~5개. 공백·쉼표는 빼고 보낸다({@link #normalizeHint}). 그 밖의 문자도 엄격하게 인코딩한다
	 * @return 연관 키워드 목록(네이버 순서). 키가 설정되지 않았으면 부르지 않고 {@code AUTH} 실패
	 */
	public NaverResult<List<KeywordVolume>> keywordVolumes(List<String> hints, String requestId) {
		if (hints.isEmpty() || hints.size() > MAX_HINTS) {
			throw new IllegalArgumentException("hints must have 1 to " + MAX_HINTS + " items");
		}
		List<String> normalized = hints.stream().map(NaverSearchAdClient::normalizeHint).toList();
		if (normalized.stream().anyMatch(String::isEmpty)) {
			throw new IllegalArgumentException("hints must not be blank");
		}
		if (!isConfigured()) {
			return NaverResult.failed(NaverErrorCode.AUTH);
		}
		URI uri;
		try {
			uri = keywordsToolUri(this.settings.baseUrl(), normalized);
		}
		catch (IllegalArgumentException | IllegalStateException ex) {
			// 주소를 만들 수 없는 값. 예외가 수집 전체를 끝내지 않도록 이 묶음의 실패로 돌려준다.
			return NaverHttp.malformed(API, requestId, "cannot build the request uri");
		}
		String timestamp = Long.toString(this.clock.millis());
		NaverResult<JsonNode> response = this.http.send(API, requestId, HttpMethod.GET, uri, (headers) -> {
			headers.set("X-Timestamp", timestamp);
			headers.set("X-API-KEY", this.settings.apiKey());
			headers.set("X-Customer", this.settings.customerId());
			headers.set("X-Signature", signature(timestamp, this.settings.secretKey()));
		}, null);
		if (!response.isOk()) {
			return NaverResult.failed(response.error());
		}
		JsonNode list = response.value().get("keywordList");
		if (list == null || !list.isArray()) {
			return NaverHttp.malformed(API, requestId, "keywordList is not an array");
		}
		List<KeywordVolume> volumes = new ArrayList<>();
		for (JsonNode item : list) {
			JsonNode keyword = item.get("relKeyword");
			if (keyword == null || !keyword.isString()) {
				return NaverHttp.malformed(API, requestId, "keywordList item has no relKeyword");
			}
			volumes.add(new KeywordVolume(keyword.stringValue(), count(item.get("monthlyPcQcCnt")),
					count(item.get("monthlyMobileQcCnt"))));
		}
		return NaverResult.ok(volumes);
	}

	/**
	 * 힌트를 URI 변수로 넘겨 엄격하게 인코딩한다. 낱말의 {@code {}}·{@code +}·{@code %}·{@code &} 등이 템플릿 문법이나 쿼리 구분자로 읽히지
	 * 않고 그대로 퍼센트 인코딩된다({@code +} → {@code %2B}). 힌트 사이의 쉼표만 구분자로 남는다.
	 */
	static URI keywordsToolUri(String baseUrl, List<String> hints) {
		StringBuilder template = new StringBuilder();
		Map<String, String> variables = new LinkedHashMap<>();
		for (int i = 0; i < hints.size(); i++) {
			if (i > 0) {
				template.append(',');
			}
			template.append("{h").append(i).append('}');
			variables.put("h" + i, hints.get(i));
		}
		return UriComponentsBuilder.fromUriString(baseUrl + KEYWORDS_TOOL_PATH)
			.queryParam("hintKeywords", template.toString())
			.queryParam("showDetail", "1")
			.encode()
			.buildAndExpand(variables)
			.toUri();
	}

	/**
	 * 힌트로 보낼 모양: 공백과 쉼표를 뺀다(네이버는 공백 든 힌트를 받지 않고, 쉼표는 힌트 구분자다).
	 */
	public static String normalizeHint(String term) {
		return HINT_REMOVED_CHARS.matcher(term).replaceAll("");
	}

	/**
	 * 검색광고에 보낼 수 있는 힌트인지: {@link #normalizeHint} 뒤에 한글 음절·영문·숫자만 남아야 한다. 그 밖의 문자({@code {}}·{@code +}·
	 * {@code %} 등)가 남는 낱말은 검색광고가 거절하거나 다른 낱말로 해석할 수 있어 보내지 않는다.
	 */
	public static boolean isSupportedHint(String hint) {
		return SUPPORTED_HINT.matcher(hint).matches();
	}

	/**
	 * 검색광고 API 서명. 메시지는 {@code {timestamp}.{method}.{uri}}이고 uri는 쿼리를 뺀 경로다.
	 */
	static String signature(String timestamp, String secretKey) {
		String message = timestamp + ".GET." + KEYWORDS_TOOL_PATH;
		try {
			Mac mac = Mac.getInstance(HMAC);
			mac.init(new SecretKeySpec(secretKey.getBytes(StandardCharsets.UTF_8), HMAC));
			return Base64.getEncoder().encodeToString(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
		}
		catch (GeneralSecurityException ex) {
			// HmacSHA256은 모든 JDK에 있다. 키 값은 메시지에 넣지 않는다.
			throw new IllegalStateException("cannot sign the search ad request");
		}
	}

	/** 정수면 그 값, {@code "< 10"}이면 그 문자열 그대로, 그 밖의 모양이면 {@code null}. */
	private static Object count(JsonNode node) {
		if (node == null) {
			return null;
		}
		if (node.isIntegralNumber() && node.canConvertToLong() && node.longValue() >= 0) {
			return node.longValue();
		}
		if (node.isString() && UNDER_TEN.equals(node.stringValue().strip())) {
			return UNDER_TEN;
		}
		return null;
	}

}
