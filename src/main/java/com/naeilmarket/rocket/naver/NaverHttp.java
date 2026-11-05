package com.naeilmarket.rocket.naver;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.function.Consumer;
import javax.net.ssl.SSLException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * 네이버 API 요청 한 번을 보내고 결과를 {@link NaverResult}로 바꾼다. 데이터랩·검색광고 클라이언트가 함께 쓴다. 소셜 로그인·AI 서버 클라이언트와 같은
 * {@code RestClient} + JDK HttpClient 방식이고 새 의존성이 없다.
 *
 * <ul>
 * <li>재시도하지 않는다(공통 ADR-014). 실패는 예외가 아니라 이유({@link NaverErrorCode})로 돌려준다.</li>
 * <li>로그에는 API 이름·상태·이유·requestId만 남긴다. 요청 주소(검색광고는 쿼리에 검색어가 있다)·본문·헤더(키)는 남기지 않는다.</li>
 * <li>리다이렉트는 따라가지 않는다. 키 헤더가 다른 주소로 가지 않게 한다.</li>
 * </ul>
 */
final class NaverHttp {

	private static final Logger logger = LoggerFactory.getLogger(NaverHttp.class);

	/** 쇼핑인사이트 응답(최대 5개 × 수십 주)은 수십 KB다. 넘으면 형식 이상으로 보고 끝까지 읽지 않는다. */
	private static final int MAX_RESPONSE_BYTES = 1024 * 1024;

	static final JsonMapper JSON = JsonMapper.builder().build();

	private final RestClient restClient;

	private final Duration readTimeout;

	NaverHttp(NaverProperties properties) {
		// HTTP/1.1로 고정한다. 요청이 작고 짧아 HTTP/2 이점이 없고, 평문 주소(테스트 가짜 서버)에서 h2c 업그레이드를 시도하지 않게 한다.
		HttpClient httpClient = HttpClient.newBuilder()
			.version(HttpClient.Version.HTTP_1_1)
			.connectTimeout(properties.connectTimeout())
			.followRedirects(HttpClient.Redirect.NEVER)
			.build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(properties.readTimeout());
		this.restClient = RestClient.builder().requestFactory(requestFactory).build();
		this.readTimeout = properties.readTimeout();
	}

	/**
	 * @param api 로그에 남길 API 이름(검색어가 들어 있지 않은 상수)
	 * @param headers 더할 헤더(키 등)
	 * @param body JSON 본문. GET이면 {@code null}
	 * @return 2xx이고 본문이 JSON 객체면 그 노드, 아니면 실패 이유
	 */
	NaverResult<JsonNode> send(String api, String requestId, HttpMethod method, URI uri, Consumer<HttpHeaders> headers,
			byte[] body) {
		long startedAt = System.nanoTime();
		Response response;
		try {
			RestClient.RequestBodySpec request = this.restClient.method(method)
				.uri(uri)
				.accept(MediaType.APPLICATION_JSON)
				.headers(headers);
			if (body != null) {
				request.contentType(MediaType.APPLICATION_JSON).body(body);
			}
			response = request.exchange((clientRequest, clientResponse) -> read(clientResponse));
		}
		catch (RestClientException ex) {
			NaverErrorCode code = isTimeout(ex, Duration.ofNanos(System.nanoTime() - startedAt), this.readTimeout)
					? NaverErrorCode.TIMEOUT : NaverErrorCode.HTTP_ERROR;
			// 예외 메시지에는 요청 주소(검색어)가 들어가므로 원인 클래스 이름만 남긴다.
			logger.warn("Naver call failed: api={} requestId={} errorCode={} reason={}", api, requestId, code,
					rootCauseName(ex));
			return NaverResult.failed(code);
		}
		if (response == null) {
			return failed(api, requestId, 0, NaverErrorCode.HTTP_ERROR, "no response");
		}
		int status = response.status();
		if (status == 401 || status == 403) {
			return failed(api, requestId, status, NaverErrorCode.AUTH, "authentication rejected");
		}
		if (status == 429) {
			return failed(api, requestId, status, NaverErrorCode.RATE_LIMITED, "rate limited");
		}
		if (status < 200 || status >= 300) {
			return failed(api, requestId, status, NaverErrorCode.HTTP_ERROR, "unexpected status");
		}
		if (response.json() == null) {
			return failed(api, requestId, status, NaverErrorCode.HTTP_ERROR, "response is not a JSON object");
		}
		return NaverResult.ok(response.json());
	}

	/** 응답 형식이 기대와 다를 때 클라이언트가 부른다. */
	static <T> NaverResult<T> malformed(String api, String requestId, String reason) {
		return failed(api, requestId, 200, NaverErrorCode.HTTP_ERROR, reason);
	}

	private static <T> NaverResult<T> failed(String api, String requestId, int status, NaverErrorCode code,
			String reason) {
		logger.warn("Naver call failed: api={} requestId={} status={} errorCode={} reason={}", api, requestId, status,
				code, reason);
		return NaverResult.failed(code);
	}

	/**
	 * 시간 초과인지. JDK 시간 초과 예외(연결 시간 초과 포함)이거나, 연결 자체의 실패가 아닌 I/O 오류가 응답 제한 시간 이상 걸린 뒤 났으면(헤더 뒤 본문이
	 * 늦어 Spring이 응답을 취소한 경우) 시간 초과로 본다. AI 서버 클라이언트와 달리 연결 시간 초과도 {@code TIMEOUT}에 넣는다(네이버 쪽 코드는
	 * 트렌드 해석의 참고 정보일 뿐이라 연결 실패와 나눌 필요가 작다).
	 */
	static boolean isTimeout(Throwable failure, Duration elapsed, Duration readTimeout) {
		boolean connectFailure = false;
		for (Throwable cause = failure; cause != null; cause = nextCause(cause)) {
			if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException) {
				return true;
			}
			connectFailure |= cause instanceof ConnectException || cause instanceof UnknownHostException
					|| cause instanceof NoRouteToHostException || cause instanceof SSLException;
		}
		return !connectFailure && elapsed.compareTo(readTimeout) >= 0;
	}

	private static Response read(ClientHttpResponse response) throws IOException {
		int status = response.getStatusCode().value();
		byte[] bytes;
		try (InputStream body = response.getBody()) {
			bytes = body.readNBytes(MAX_RESPONSE_BYTES + 1);
		}
		if (bytes.length == 0 || bytes.length > MAX_RESPONSE_BYTES) {
			return new Response(status, null);
		}
		try {
			JsonNode json = JSON.readTree(bytes);
			return new Response(status, (json != null && json.isObject()) ? json : null);
		}
		catch (JacksonException ex) {
			return new Response(status, null);
		}
	}

	private static Throwable nextCause(Throwable throwable) {
		Throwable cause = throwable.getCause();
		return (cause != throwable) ? cause : null;
	}

	private static String rootCauseName(Throwable ex) {
		Throwable root = ex;
		while (nextCause(root) != null) {
			root = nextCause(root);
		}
		return root.getClass().getSimpleName();
	}

	/**
	 * @param json JSON 객체로 읽은 본문. 비었거나 객체가 아니거나 너무 크면 {@code null}
	 */
	private record Response(int status, JsonNode json) {

		// 본문에 검색어가 들어 있어 로그에 남기지 않는다.
		@Override
		public String toString() {
			return "Response[status=" + this.status + "]";
		}

	}

}
