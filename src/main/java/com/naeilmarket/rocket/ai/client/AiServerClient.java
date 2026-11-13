package com.naeilmarket.rocket.ai.client;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Objects;
import java.util.regex.Pattern;
import javax.net.ssl.SSLException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.error.ForwardedErrorException;
import com.naeilmarket.rocket.common.web.RequestIdFilter;

/**
 * AI 서버({@code /ai/v1}) 호출 클라이언트(ROC-185). 브라우저는 backend만 부르고 AI 서버는 backend만 부른다(공통 ADR-001).
 * 호출 종류에 상관없는 범용 클라이언트라서 요청 본문 형식(인사이트 등)은 부르는 쪽(ROC-186·187)이 정한다.
 *
 * <p><b>호출 전 권한 확인은 부르는 쪽 책임이다.</b> 이 클라이언트는 사용자가 이 상품·기간을 AI에 물을 수 있는지(자사 상품인지
 * 등)를 확인하지 않는다. {@code Ownership}으로 소유를 확인한 뒤에 부르고, AI 서버에는 상품 ID 같은 식별자만 넘긴다.
 *
 * <p>요청마다 {@code X-Request-Id}(공통 ADR-019), 서비스 토큰이 설정돼 있으면 {@code Authorization: Bearer}를 싣는다.
 * requestId는 인자로 받는다. 백그라운드 스레드에서는 요청 스레드의 MDC·요청 속성을 쓸 수 없어서다.
 *
 * <p><b>{@code path}와 {@code jobId}에 사용자 입력을 그대로 넣지 않는다.</b> {@code path}는 내부 상수 경로만, {@code jobId}는
 * 이전 접수 응답에서 받은 값만 쓴다. 형식을 어기면 호출 버그로 보고 {@link IllegalArgumentException}을 던진다.
 *
 * <p>AI가 돌려준 오류의 {@code message}·{@code details}는 {@link AiErrorLimits}의 제한(message 500자, details 8KB·5단계)을 적용한
 * 값이다. {@link AiJobError}에도 같은 제한을 적용한다. 그래도 값 자체는 AI가 쓴 것이므로, 부르는 쪽이 화면에 보낼 때 어떤
 * 필드를 노출할지 정한다.
 *
 * <p>재시도하지 않는다(공통 ADR-014: 재시도는 AI 서버가 최초 포함 3번까지 하고 backend는 하지 않는다. 접수 POST를 다시 보내면
 * 같은 작업이 둘 생길 수 있다). 연결 {@code rocket.ai.connect-timeout}(3초), 응답 {@code rocket.ai.read-timeout}(5초)
 * 안에 끝나지 않으면 실패한다.
 *
 * <p>오류 변환(docs/adr/2026-11-04-ai-server-client.md):
 * <ul>
 * <li>AI가 공통 오류 형식({@code {"error":{code,message,details}}})으로 보낸 4xx·5xx → {@link ForwardedErrorException}
 * (상태·code·message·details 그대로, 공통 ADR-011). 단 401·403은 서비스 간 인증 실패라 사용자 로그인 문제가 아니므로 아래
 * 503으로 바꾸고 원래 상태·code를 WARN 로그에 남긴다.</li>
 * <li>연결 실패·주소 미설정·형식을 알 수 없는 응답 → 503 {@link ErrorCode#AI_UNAVAILABLE}</li>
 * <li>응답 시간 초과 → 504 {@link ErrorCode#AI_TIMEOUT}</li>
 * </ul>
 * 서비스 토큰 값은 로그·예외 메시지에 남기지 않고, 예외에 원인(요청 URL이 든 라이브러리 예외)을 붙이지 않는다.
 */
@Component
@EnableConfigurationProperties(AiProperties.class)
public class AiServerClient {

	private static final Logger logger = LoggerFactory.getLogger(AiServerClient.class);

	/** AI 서버 API 명세서 §3 Base. 배포 주소({@code AI_BASE_URL})가 아니라 API 버전이라 코드에 둔다. */
	static final String API_PREFIX = "/ai/v1";

	/**
	 * 정상 응답 본문의 기본 상한. 넘으면 형식 이상으로 보고 끝까지 읽지 않는다. 이미지 base64처럼 큰 결과를 주는 작업 종류만
	 * {@link #getJob(String, String, int)}로 호출마다 더 큰 상한을 준다(ROC-303).
	 */
	public static final int DEFAULT_MAX_RESPONSE_BYTES = 1024 * 1024;

	private static final String DEFAULT_FORWARDED_MESSAGE = "AI 서버에서 오류가 발생했습니다.";

	/** X-Request-Id 헤더로 보낼 수 있는 값. 줄바꿈 등이 든 값은 헤더 주입이 되므로 쓰지 않고 새로 만든다. */
	private static final Pattern REQUEST_ID = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

	/** 경로 조각으로 안전한 jobId. 이 밖의 값은 경로를 바꿀 수 있어 호출 전에 거부한다. */
	private static final Pattern JOB_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

	static final JsonMapper JSON = JsonMapper.builder().build();

	private final AiProperties properties;

	private final RestClient restClient;

	public AiServerClient(AiProperties properties) {
		this.properties = properties;
		this.restClient = restClient(properties);
	}

	/**
	 * AI 서버에 작업을 접수한다({@code POST /ai/v1{path}}, 202).
	 *
	 * @param path API 경로. {@code /ai/v1} 뒤의 경로로 {@code /}로 시작하고 {@code ?}·{@code #}·{@code ..}가 없어야 한다
	 * (예: {@code /insights}). 사용자 입력을 그대로 넣지 않고 내부 상수 경로만 쓴다
	 * @param body 요청 본문. camelCase JSON으로 보낸다
	 * @param requestId 이 호출을 일으킨 backend 요청의 requestId. 비어 있으면 새로 만들고 로그를 남긴다
	 * @return 접수 응답
	 * @throws ForwardedErrorException AI가 공통 오류 형식으로 4xx·5xx를 돌려줬을 때(400·AI_BUDGET_EXCEEDED 등)
	 * @throws BusinessException 503 {@code AI_UNAVAILABLE}·504 {@code AI_TIMEOUT}
	 * @throws IllegalArgumentException 경로가 {@code /}로 시작하지 않거나 {@code ?}·{@code #}·{@code ..}가 있을 때, 본문을
	 * JSON으로 바꿀 수 없을 때
	 */
	public AiJobAccepted submit(String path, Object body, String requestId) {
		requireConstantPath(path);
		Objects.requireNonNull(body, "body");
		byte[] payload = serialize(body);
		String id = resolveRequestId(requestId);
		JsonNode json = exchange("submit", id, HttpMethod.POST, requestUri(path), payload, DEFAULT_MAX_RESPONSE_BYTES);
		String jobId = text(json, "jobId");
		String type = text(json, "type");
		AiJobStatus status = AiJobStatus.fromName(text(json, "status"));
		if (jobId == null || type == null || status == null) {
			throw malformed("submit", id, 200, "accepted response has no usable jobId/type/status");
		}
		return new AiJobAccepted(jobId, type, status);
	}

	/**
	 * 접수한 작업에 이어 갈 입력을 보낸다({@code POST /ai/v1{resourcePath}/{jobId}{actionPath}}, 202). 1차 아이디어 분석이 네이버 조회
	 * 결과를 보내는 {@code /idea-analyses/{jobId}/naver-results}(ai#72)가 쓴다. 응답의 {@code status}(보통 {@code RUNNING})를 돌려준다.
	 * 접수와 같이 재시도하지 않는다.
	 *
	 * @param resourcePath {@code jobId} 앞의 경로(예: {@code /idea-analyses}). {@link #submit}의 {@code path}와 같은 규칙의 내부 상수
	 * @param jobId AI 서버가 접수 응답으로 준 작업 ID. {@code [A-Za-z0-9_-]{1,64}}만 허용하고 경로 한 칸으로 인코딩한다
	 * @param actionPath {@code jobId} 뒤의 경로(예: {@code /naver-results}). 같은 규칙의 내부 상수
	 * @param body 요청 본문. camelCase JSON으로 보낸다
	 * @param requestId 이 호출을 일으킨 backend 요청의 requestId. 비어 있으면 새로 만들고 로그를 남긴다
	 * @return 응답의 작업 상태
	 * @throws ForwardedErrorException AI가 공통 오류 형식으로 4xx·5xx를 돌려줬을 때(404 {@code JOB_NOT_FOUND}·409
	 * {@code JOB_NOT_WAITING} 등)
	 * @throws BusinessException 503 {@code AI_UNAVAILABLE}·504 {@code AI_TIMEOUT}
	 * @throws IllegalArgumentException 경로·jobId가 규칙에 맞지 않거나 본문을 JSON으로 바꿀 수 없을 때
	 */
	public AiJobStatus sendToJob(String resourcePath, String jobId, String actionPath, Object body, String requestId) {
		requireConstantPath(resourcePath);
		requireConstantPath(actionPath);
		requireJobId(jobId);
		Objects.requireNonNull(body, "body");
		byte[] payload = serialize(body);
		String id = resolveRequestId(requestId);
		URI uri = null;
		if (this.properties.isBaseUrlConfigured()) {
			uri = UriComponentsBuilder
				.fromUriString(this.properties.baseUrl() + API_PREFIX + resourcePath + "/{jobId}" + actionPath)
				.encode()
				.buildAndExpand(jobId)
				.toUri();
		}
		JsonNode json = exchange("sendToJob", id, HttpMethod.POST, uri, payload, DEFAULT_MAX_RESPONSE_BYTES);
		AiJobStatus status = AiJobStatus.fromName(text(json, "status"));
		if (status == null) {
			throw malformed("sendToJob", id, 200, "accepted response has no usable status");
		}
		return status;
	}

	/**
	 * AI 서버의 작업 상태·결과를 조회한다({@code GET /ai/v1/jobs/{jobId}}). 작업이 있으면 진행 중이든 실패든 200이고,
	 * 없거나 보관 기간이 지났으면 404 {@code JOB_NOT_FOUND}({@link ForwardedErrorException})다.
	 *
	 * @param jobId AI 서버가 접수 응답으로 준 작업 ID. {@code [A-Za-z0-9_-]{1,64}}만 허용한다. 사용자 입력을 그대로 넣지 않는다
	 * @param requestId 이 호출을 일으킨 backend 요청의 requestId. 비어 있으면 새로 만들고 로그를 남긴다
	 * @throws ForwardedErrorException AI가 공통 오류 형식으로 4xx·5xx를 돌려줬을 때
	 * @throws BusinessException 503 {@code AI_UNAVAILABLE}·504 {@code AI_TIMEOUT}
	 * @throws IllegalArgumentException jobId가 {@code [A-Za-z0-9_-]{1,64}}이 아닐 때
	 */
	public AiJob getJob(String jobId, String requestId) {
		return getJob(jobId, requestId, DEFAULT_MAX_RESPONSE_BYTES);
	}

	/**
	 * {@link #getJob(String, String)}와 같고 응답 본문 상한만 호출마다 정한다. 결과에 이미지 base64가 들어 있는 작업(대표 이미지 생성,
	 * ROC-303)처럼 기본 상한({@value #DEFAULT_MAX_RESPONSE_BYTES}바이트)보다 큰 응답을 받아야 하는 종류가 쓴다. 상한을 넘으면 형식 이상으로
	 * 보고 503 {@code AI_UNAVAILABLE}이며, 크기(상한)만 WARN으로 남기고 본문은 남기지 않는다.
	 * @param maxResponseBytes 읽을 수 있는 응답 본문의 최대 바이트. 1 이상
	 * @throws IllegalArgumentException maxResponseBytes가 1보다 작을 때
	 */
	public AiJob getJob(String jobId, String requestId, int maxResponseBytes) {
		requireJobId(jobId);
		if (maxResponseBytes < 1) {
			throw new IllegalArgumentException("maxResponseBytes must be at least 1");
		}
		String id = resolveRequestId(requestId);
		URI uri = null;
		if (this.properties.isBaseUrlConfigured()) {
			uri = UriComponentsBuilder.fromUriString(this.properties.baseUrl() + API_PREFIX + "/jobs/{jobId}")
				.encode()
				.buildAndExpand(jobId)
				.toUri();
		}
		JsonNode json = exchange("getJob", id, HttpMethod.GET, uri, null, maxResponseBytes);
		String responseJobId = text(json, "jobId");
		String type = text(json, "type");
		AiJobStatus status = AiJobStatus.fromName(text(json, "status"));
		if (responseJobId == null || type == null || status == null) {
			throw malformed("getJob", id, 200, "job response has no usable jobId/type/status");
		}
		if (!responseJobId.equals(jobId)) {
			// 다른 작업의 결과를 이 작업의 것으로 돌려주지 않는다.
			throw malformed("getJob", id, 200, "job response jobId differs from the requested jobId");
		}
		JsonNode attempts = json.get("attempts");
		JsonNode result = json.get("result");
		return new AiJob(responseJobId, type, status, text(json, "traceId"),
				(attempts != null && attempts.isIntegralNumber() && attempts.canConvertToInt()) ? attempts.intValue()
						: null,
				(result == null || result.isNull()) ? null : result, jobError(json.get("error")));
	}

	private static void requireConstantPath(String path) {
		if (path == null || !path.startsWith("/") || path.contains("?") || path.contains("#") || path.contains("..")) {
			throw new IllegalArgumentException("path must start with '/' and must not contain '?', '#' or '..'");
		}
	}

	private static void requireJobId(String jobId) {
		if (jobId == null || !JOB_ID.matcher(jobId).matches()) {
			throw new IllegalArgumentException("jobId must match [A-Za-z0-9_-]{1,64}");
		}
	}

	/**
	 * 요청을 한 번 보내고 2xx의 JSON 객체 본문을 돌려준다. 그 밖의 결과는 모두 예외로 바꾼다. 재시도하지 않는다.
	 *
	 * @param uri 요청 주소. 주소 설정이 비어 있으면 {@code null}이고 연결하지 않고 503이다
	 */
	private JsonNode exchange(String operation, String requestId, HttpMethod method, URI uri, byte[] payload,
			int maxResponseBytes) {
		if (!this.properties.isBaseUrlConfigured() || uri == null) {
			logger.warn("AI call skipped: operation={} requestId={} reason=rocket.ai.base-url is not configured",
					operation, requestId);
			throw unavailable();
		}
		AiResponse response;
		long startedAt = System.nanoTime();
		try {
			RestClient.RequestBodySpec request = this.restClient.method(method)
				.uri(uri)
				.accept(MediaType.APPLICATION_JSON)
				.header(RequestIdFilter.HEADER, requestId);
			if (this.properties.hasServiceToken()) {
				request.headers((headers) -> headers.setBearerAuth(this.properties.serviceToken()));
			}
			if (payload != null) {
				request.contentType(MediaType.APPLICATION_JSON).body(payload);
			}
			response = request.exchange((clientRequest, clientResponse) -> read(clientResponse, maxResponseBytes));
		}
		catch (RestClientException ex) {
			throw transportFailure(operation, requestId, ex, Duration.ofNanos(System.nanoTime() - startedAt));
		}
		if (response == null) {
			throw malformed(operation, requestId, 0, "no response");
		}
		if (response.tooLarge()) {
			// 본문(작업 결과)은 로그에 남기지 않는다. 읽은 바이트가 상한을 넘었다는 것만 남긴다.
			logger.warn("AI response body exceeds the limit: operation={} requestId={} status={} limitBytes={}", operation,
					requestId, response.status(), maxResponseBytes);
			throw unavailable();
		}
		if (response.status() >= 200 && response.status() < 300) {
			if (response.json() == null) {
				throw malformed(operation, requestId, response.status(), "response is not a JSON object");
			}
			return response.json();
		}
		throw errorFor(operation, requestId, response);
	}

	private RuntimeException errorFor(String operation, String requestId, AiResponse response) {
		int status = response.status();
		JsonNode error = (response.json() != null) ? response.json().get("error") : null;
		String code = (error != null && error.isObject()) ? text(error, "code") : null;
		boolean recognized = ForwardedErrorException.isValidCode(code);
		if (status == 401 || status == 403) {
			// 서비스 간 인증 실패(토큰 불일치·누락)는 사용자 로그인 문제가 아니다. 브라우저에는 503으로 알리고 원인은 로그에만 남긴다.
			logger.warn("AI service authentication rejected: operation={} requestId={} status={} code={}", operation,
					requestId, status, recognized ? code : "(unrecognized)");
			return unavailable();
		}
		if (recognized && status >= 400 && status <= 599) {
			return new ForwardedErrorException(HttpStatusCode.valueOf(status), code, forwardedMessage(error),
					AiErrorLimits.limitDetails(error.get("details")));
		}
		return malformed(operation, requestId, status, "error response is not in the common error format");
	}

	private BusinessException transportFailure(String operation, String requestId, RestClientException ex,
			Duration elapsed) {
		if (isResponseTimeout(ex, elapsed, this.properties.readTimeout())) {
			logger.warn("AI call timed out: operation={} requestId={} readTimeout={}", operation, requestId,
					this.properties.readTimeout());
			return new BusinessException(ErrorCode.AI_TIMEOUT);
		}
		// 예외 메시지에는 요청 URL이 들어가므로 원인 예외는 붙이지 않고 클래스 이름만 남긴다.
		logger.warn("AI call failed: operation={} requestId={} reason={}", operation, requestId, rootCauseName(ex));
		return unavailable();
	}

	/**
	 * 응답을 기다리다 제한 시간이 지났는지.
	 * <ul>
	 * <li>연결 시간 초과({@link HttpConnectTimeoutException})는 연결 실패라 아니다.</li>
	 * <li>JDK가 요청 시간 초과 예외({@link HttpTimeoutException})를 내면 맞다(헤더가 늦은 경우).</li>
	 * <li>헤더는 왔는데 본문이 늦으면 Spring이 제한 시간에 응답을 취소하고 본문 스트림을 닫아, 시간 초과 예외가 아니라 일반
	 * {@code IOException("closed")}가 난다. 그래서 호출이 읽기 제한 시간 이상 걸렸고 연결 자체의 실패가 아니면 시간 초과로 본다.
	 * 연결 재설정처럼 연결은 됐다가 {@code read-timeout} 이상 기다린 뒤 끊긴 비연결 I/O 오류도 504다(JDK가 GET을 자동으로 한 번
	 * 더 보낸 경우의 합산 시간 포함).</li>
	 * <li>연결 실패 계열은 시간이 얼마나 걸렸든 504가 아니다: 연결 거부·주소 해석 실패·경로 없음·TLS 오류({@link SSLException}).</li>
	 * </ul>
	 */
	static boolean isResponseTimeout(Throwable failure, Duration elapsed, Duration readTimeout) {
		boolean connectFailure = false;
		boolean timeoutType = false;
		for (Throwable cause = failure; cause != null; cause = nextCause(cause)) {
			if (cause instanceof HttpConnectTimeoutException) {
				return false;
			}
			connectFailure |= cause instanceof ConnectException || cause instanceof UnknownHostException
					|| cause instanceof NoRouteToHostException || cause instanceof SSLException;
			timeoutType |= cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException;
		}
		return timeoutType || (!connectFailure && elapsed.compareTo(readTimeout) >= 0);
	}

	private static BusinessException malformed(String operation, String requestId, int status, String reason) {
		logger.warn("AI response not recognized: operation={} requestId={} status={} reason={}", operation, requestId,
				status, reason);
		return unavailable();
	}

	private static BusinessException unavailable() {
		return new BusinessException(ErrorCode.AI_UNAVAILABLE);
	}

	private static String forwardedMessage(JsonNode error) {
		String message = text(error, "message");
		return (message != null) ? AiErrorLimits.limitMessage(message) : DEFAULT_FORWARDED_MESSAGE;
	}

	private static AiJobError jobError(JsonNode error) {
		if (error == null || !error.isObject()) {
			return null;
		}
		return new AiJobError(text(error, "code"), AiErrorLimits.limitMessage(text(error, "message")),
				AiErrorLimits.limitDetails(error.get("details")));
	}

	/** 필드가 비어 있지 않은 문자열이면 그 값, 없거나 문자열이 아니면 {@code null}. */
	private static String text(JsonNode node, String field) {
		JsonNode value = node.get(field);
		if (value == null || !value.isString()) {
			return null;
		}
		String text = value.stringValue();
		return text.isBlank() ? null : text;
	}

	private static byte[] serialize(Object body) {
		try {
			return JSON.writeValueAsBytes(body);
		}
		catch (JacksonException ex) {
			// 본문 내용이 메시지에 들어갈 수 있어 원인은 붙이지 않는다.
			throw new IllegalArgumentException("body cannot be serialized to JSON: " + body.getClass().getName());
		}
	}

	private URI requestUri(String path) {
		if (!this.properties.isBaseUrlConfigured()) {
			return null;
		}
		return URI.create(this.properties.baseUrl() + API_PREFIX + path);
	}

	private static String resolveRequestId(String requestId) {
		if (requestId != null && REQUEST_ID.matcher(requestId).matches()) {
			return requestId;
		}
		String generated = RequestIdFilter.newRequestId();
		logger.warn("requestId is missing or not usable for the AI call; generated {}", generated);
		return generated;
	}

	private static AiResponse read(ClientHttpResponse response, int maxResponseBytes) throws IOException {
		int status = response.getStatusCode().value();
		byte[] bytes;
		try (InputStream body = response.getBody()) {
			// 상한보다 한 바이트 더 읽어 넘었는지만 안다. 끝까지 읽지 않는다.
			// 상한이 int 최대여도 +1이 넘치지 않게 한다(넘치면 읽기 전에 예외가 난다).
			bytes = body.readNBytes((int) Math.min(maxResponseBytes + 1L, Integer.MAX_VALUE));
		}
		if (bytes.length > maxResponseBytes) {
			return new AiResponse(status, null, true);
		}
		if (bytes.length == 0) {
			return new AiResponse(status, null, false);
		}
		try {
			JsonNode json = JSON.readTree(bytes);
			return new AiResponse(status, (json != null && json.isObject()) ? json : null, false);
		}
		catch (JacksonException ex) {
			return new AiResponse(status, null, false);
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
	 * JDK HttpClient를 쓴다. 리다이렉트는 따라가지 않고(AI 서버는 바로 응답한다), 내부망 평문 HTTP라 HTTP/1.1로 고정한다.
	 * {@code read-timeout}은 요청을 보낸 뒤 응답 본문까지 받는 전체 시간의 상한이다(Spring {@code JdkClientHttpRequest}가
	 * 시간이 지나면 응답을 취소하고 본문 스트림을 닫는다).
	 */
	private static RestClient restClient(AiProperties properties) {
		HttpClient httpClient = HttpClient.newBuilder()
			.version(HttpClient.Version.HTTP_1_1)
			.connectTimeout(properties.connectTimeout())
			.followRedirects(HttpClient.Redirect.NEVER)
			.build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(properties.readTimeout());
		return RestClient.builder().requestFactory(requestFactory).build();
	}

	/**
	 * @param status 응답 HTTP 상태
	 * @param json JSON 객체로 읽은 본문. 비었거나 JSON 객체가 아니거나 너무 크면 {@code null}
	 */
	private record AiResponse(int status, JsonNode json, boolean tooLarge) {

		// 본문에 작업 결과가 들어 있어 로그에 남기지 않는다.
		@Override
		public String toString() {
			return "AiResponse[status=" + this.status + "]";
		}

	}

}
