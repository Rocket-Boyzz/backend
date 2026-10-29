package com.naeilmarket.rocket.consumer.oauth;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.naeilmarket.rocket.consumer.entity.OAuthProvider;

/**
 * 제공자 공통 흐름: 인가 코드 → 제공자 access token(토큰 엔드포인트) → 고유 ID(사용자 정보 엔드포인트).
 * 제공자마다 다른 것은 토큰 요청 변수, 인가 코드 거부를 뜻하는 오류 코드, 고유 ID 위치뿐이라 하위 클래스가 정한다.
 *
 * <ul>
 * <li>재시도하지 않는다. 인가 코드는 한 번만 쓸 수 있어 토큰 요청을 다시 보내면 거부될 수 있다.</li>
 * <li>제공자 access token은 고유 ID 조회에만 쓰고 버린다. 저장·로그하지 않는다.</li>
 * <li>응답 본문은 직접 JSON으로 읽는다. 제공자가 Content-Type을 JSON이 아니게 보내도 같은 규칙으로 판단하기 위해서다.
 * 원문은 로그·예외 메시지에 넣지 않는다.</li>
 * </ul>
 */
abstract class AbstractOAuthProviderClient implements OAuthProviderClient {

	static final String STEP_TOKEN = "token request";

	static final String STEP_USER_INFO = "user info request";

	/** 제공자 오류 코드를 로그에 남길 때의 최대 길이. 오류 코드는 짧은 식별자라 넘으면 자른다. */
	static final int MAX_LOGGED_ERROR_LENGTH = 64;

	/** 로그에 남길 수 있는 오류 코드 문자. 나머지(공백·따옴표·줄바꿈 등)는 지워 로그 위조와 원문 유출을 막는다. */
	private static final Pattern UNSAFE_ERROR_CHARS = Pattern.compile("[^A-Za-z0-9_.-]");

	/** 토큰·사용자 정보 응답은 몇 KB 이하다. 더 큰 응답은 형식 이상으로 보고 끝까지 읽지 않는다. */
	private static final int MAX_RESPONSE_BYTES = 64 * 1024;

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final TypeReference<Map<String, Object>> JSON_OBJECT = new TypeReference<>() {
	};

	private final OAuthProvider provider;

	private final OAuthProperties.Provider settings;

	private final RestClient restClient;

	AbstractOAuthProviderClient(OAuthProvider provider, OAuthProperties.Provider settings, RestClient restClient) {
		this.provider = provider;
		this.settings = settings;
		this.restClient = restClient;
	}

	@Override
	public final OAuthProvider provider() {
		return this.provider;
	}

	@Override
	public final String fetchProviderUid(AuthorizationCodeRequest request) {
		String accessToken = exchangeCode(request);
		return fetchUid(accessToken);
	}

	OAuthProperties.Provider settings() {
		return this.settings;
	}

	/**
	 * 토큰 엔드포인트에 보낼 폼 변수. {@code client_secret}은 여기서만 쓰고 로그에 남기지 않는다.
	 */
	abstract MultiValueMap<String, String> tokenRequestParameters(AuthorizationCodeRequest request);

	/**
	 * 토큰 응답의 {@code error} 값 가운데 사용자가 보낸 값(인가 코드·redirectUri)이 거부됐다는 뜻인 것과, 그때 알려 줄 입력 항목
	 * ({@link InvalidAuthorizationCodeException#FIELD_CODE}·{@link InvalidAuthorizationCodeException#FIELD_REDIRECT_URI}).
	 * 400 {@code INVALID_INPUT}으로 응답한다. 나머지 오류 코드(클라이언트 인증 실패 등)는 서버 설정·제공자 문제로 보고
	 * {@link OAuthProviderException}이다.
	 */
	abstract Map<String, String> rejectedInputErrors();

	/**
	 * {@link #rejectedInputErrors()} 가운데 키 설정 오류일 수도 있는 것. 서비스가 INFO 대신 WARN으로 남긴다. 기본은 없음.
	 */
	Set<String> possibleMisconfigurationErrors() {
		return Set.of();
	}

	/**
	 * 사용자 정보 응답에서 고유 ID 값을 꺼낸다. 없으면 {@code null}. 다른 필드는 읽지 않는다.
	 */
	abstract Object extractUid(Map<String, Object> userInfo);

	/**
	 * 사용자 정보 요청에 더할 헤더. 기본은 없음.
	 */
	void addUserInfoHeaders(HttpHeaders headers) {
	}

	private String exchangeCode(AuthorizationCodeRequest request) {
		ProviderResponse response = call(STEP_TOKEN, () -> this.restClient.post()
			.uri(this.settings.tokenUri())
			.contentType(MediaType.APPLICATION_FORM_URLENCODED)
			.accept(MediaType.APPLICATION_JSON)
			.body(tokenRequestParameters(request))
			.exchange((clientRequest, clientResponse) -> read(clientResponse)));
		// 네이버는 오류도 본문의 error 필드로 알려 주므로 HTTP 상태보다 error 필드를 먼저 본다.
		Object error = (response.body() != null) ? response.body().get("error") : null;
		if (error instanceof String errorCode && !errorCode.isBlank()) {
			String field = rejectedInputErrors().get(errorCode);
			if (field != null) {
				throw new InvalidAuthorizationCodeException(this.provider, safeErrorCode(errorCode), field,
						possibleMisconfigurationErrors().contains(errorCode));
			}
			throw failure(STEP_TOKEN, "status " + response.status().value() + ", error " + safeErrorCode(errorCode));
		}
		if (!response.status().is2xxSuccessful()) {
			throw failure(STEP_TOKEN, "status " + response.status().value());
		}
		if (response.body() == null) {
			throw failure(STEP_TOKEN, "response is not a JSON object");
		}
		if (!(response.body().get("access_token") instanceof String accessToken) || accessToken.isBlank()) {
			throw failure(STEP_TOKEN, "access_token missing");
		}
		return accessToken;
	}

	private String fetchUid(String accessToken) {
		ProviderResponse response = call(STEP_USER_INFO, () -> this.restClient.get()
			.uri(this.settings.userInfoUri())
			.headers((headers) -> {
				headers.setBearerAuth(accessToken);
				headers.setAccept(List.of(MediaType.APPLICATION_JSON));
				addUserInfoHeaders(headers);
			})
			.exchange((clientRequest, clientResponse) -> read(clientResponse)));
		// 방금 받은 토큰이 거부되면 사용자 쪽 문제가 아니라 제공자·설정 문제다.
		if (!response.status().is2xxSuccessful()) {
			throw failure(STEP_USER_INFO, "status " + response.status().value());
		}
		if (response.body() == null) {
			throw failure(STEP_USER_INFO, "response is not a JSON object");
		}
		String uid = normalizeUid(extractUid(response.body()));
		if (uid == null) {
			throw failure(STEP_USER_INFO, "unique id missing");
		}
		return uid;
	}

	/**
	 * 고유 ID를 문자열로 바꾼다. 카카오 {@code id}는 숫자(Long), 네이버·Google은 문자열이다.
	 * 소수·불린·객체처럼 ID가 될 수 없는 값은 {@code null}.
	 */
	private static String normalizeUid(Object value) {
		if (value instanceof String text) {
			return text.isBlank() ? null : text;
		}
		if (value instanceof Integer || value instanceof Long || value instanceof BigInteger) {
			return value.toString();
		}
		return null;
	}

	private ProviderResponse call(String step, ProviderCall call) {
		try {
			ProviderResponse response = call.execute();
			if (response == null) {
				throw failure(step, "no response");
			}
			return response;
		}
		catch (RestClientException ex) {
			// 연결 실패·제한 시간 초과 등. 예외 메시지에 요청 URL이 들어가지만 원인 예외는 붙이지 않고 클래스 이름만 남긴다.
			throw failure(step, rootCauseName(ex));
		}
	}

	/**
	 * 제공자 오류 코드를 로그에 남길 수 있는 모양으로 바꾼다. 허용 문자({@code [A-Za-z0-9_.-]}) 밖은 지우고 64자에서 자른다.
	 */
	static String safeErrorCode(String errorCode) {
		String safe = UNSAFE_ERROR_CHARS.matcher(errorCode).replaceAll("");
		if (safe.length() > MAX_LOGGED_ERROR_LENGTH) {
			safe = safe.substring(0, MAX_LOGGED_ERROR_LENGTH);
		}
		return safe.isEmpty() ? "(unprintable)" : safe;
	}

	private OAuthProviderException failure(String step, String reason) {
		return new OAuthProviderException(this.provider, step, reason);
	}

	private static ProviderResponse read(ClientHttpResponse response) throws IOException {
		HttpStatusCode status = response.getStatusCode();
		byte[] bytes;
		try (InputStream body = response.getBody()) {
			bytes = body.readNBytes(MAX_RESPONSE_BYTES + 1);
		}
		if (bytes.length == 0 || bytes.length > MAX_RESPONSE_BYTES) {
			return new ProviderResponse(status, null);
		}
		try {
			return new ProviderResponse(status, JSON.readValue(new String(bytes, StandardCharsets.UTF_8), JSON_OBJECT));
		}
		catch (JacksonException ex) {
			return new ProviderResponse(status, null);
		}
	}

	private static String rootCauseName(Throwable ex) {
		Throwable root = ex;
		while (root.getCause() != null && root.getCause() != root) {
			root = root.getCause();
		}
		return root.getClass().getSimpleName();
	}

	@FunctionalInterface
	private interface ProviderCall {

		ProviderResponse execute();

	}

	/**
	 * @param status 제공자 응답 상태
	 * @param body JSON 객체로 읽은 본문. 비었거나 JSON 객체가 아니면 {@code null}
	 */
	private record ProviderResponse(HttpStatusCode status, Map<String, Object> body) {

		// 본문에 제공자 토큰이 들어 있어 로그에 남기지 않는다.
		@Override
		public String toString() {
			return "ProviderResponse[status=" + this.status + "]";
		}

	}

}
