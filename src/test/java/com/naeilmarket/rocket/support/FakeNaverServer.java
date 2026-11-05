package com.naeilmarket.rocket.support;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * 네이버 데이터랩 쇼핑인사이트({@code /v1/datalab/shopping/...})와 검색광고({@code /keywordstool})를 흉내 내는 로컬 HTTP 서버(ROC-195).
 * {@link FakeAiServer}와 같은 방식(JDK HttpServer, 실제 소켓)이고, 검색광고가 쿼리 문자열을 쓰므로 받은 요청의 쿼리도 기록한다.
 *
 * <p>메서드·경로마다 응답을 정하고, 요청 본문에 특정 글자가 있을 때만 쓰는 응답을 먼저 맞춰 본다(같은 경로에 키워드별로 다른 응답).
 * 정하지 않은 경로는 500이다.
 */
public final class FakeNaverServer {

	private final HttpServer server;

	private final ExecutorService executor = Executors.newFixedThreadPool(4);

	private final Map<String, Stub> stubs = new ConcurrentHashMap<>();

	private final List<BodyStub> bodyStubs = new CopyOnWriteArrayList<>();

	private final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();

	private FakeNaverServer(HttpServer server) {
		this.server = server;
	}

	public static FakeNaverServer start() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
			FakeNaverServer fake = new FakeNaverServer(server);
			server.createContext("/", fake::handle);
			server.setExecutor(fake.executor);
			server.start();
			return fake;
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	/** 서버 주소({@code http://127.0.0.1:포트}). */
	public String baseUrl() {
		return "http://127.0.0.1:" + this.server.getAddress().getPort();
	}

	public void stop() {
		this.server.stop(0);
		this.executor.shutdownNow();
	}

	public void respond(String method, String path, int status, String body) {
		this.stubs.put(key(method, path), new Stub(status, body, 0));
	}

	/** 응답 헤더를 보내기 전에 지정한 시간 동안 기다린다. */
	public void respondAfter(String method, String path, int status, String body, long delayMillis) {
		this.stubs.put(key(method, path), new Stub(status, body, delayMillis));
	}

	/** 요청 본문에 {@code bodyContains}가 있을 때만 이 응답을 준다. 먼저 등록한 것부터 맞춰 본다. */
	public void respondWhenBodyContains(String method, String path, String bodyContains, int status, String body) {
		this.bodyStubs.add(new BodyStub(key(method, path), bodyContains, new Stub(status, body, 0)));
	}

	public void reset() {
		this.stubs.clear();
		this.bodyStubs.clear();
		this.requests.clear();
	}

	public List<RecordedRequest> requests() {
		return List.copyOf(this.requests);
	}

	public List<RecordedRequest> requests(String method, String path) {
		return this.requests.stream()
			.filter((request) -> request.method().equals(method) && request.path().equals(path))
			.toList();
	}

	private void handle(HttpExchange exchange) throws IOException {
		String body;
		try (InputStream in = exchange.getRequestBody()) {
			body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		String method = exchange.getRequestMethod();
		String path = exchange.getRequestURI().getRawPath();
		String rawQuery = exchange.getRequestURI().getRawQuery();
		Map<String, String> headers = exchange.getRequestHeaders()
			.entrySet()
			.stream()
			.filter((entry) -> !entry.getValue().isEmpty())
			.collect(Collectors.toMap((entry) -> entry.getKey().toLowerCase(Locale.ROOT),
					(entry) -> entry.getValue().get(0), (first, second) -> first));
		this.requests.add(new RecordedRequest(method, path, rawQuery, headers, body));
		Stub stub = this.bodyStubs.stream()
			.filter((candidate) -> candidate.key().equals(key(method, path)) && body.contains(candidate.bodyContains()))
			.map(BodyStub::stub)
			.findFirst()
			.orElseGet(() -> this.stubs.getOrDefault(key(method, path), new Stub(500, "{\"unstubbed\":true}", 0)));
		sleep(stub.delayMillis());
		byte[] bytes = stub.body().getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
		try {
			exchange.sendResponseHeaders(stub.status(), (bytes.length == 0) ? -1 : bytes.length);
			if (bytes.length > 0) {
				try (OutputStream out = exchange.getResponseBody()) {
					out.write(bytes);
				}
			}
		}
		catch (IOException ex) {
			// 제한 시간이 지나 클라이언트가 먼저 연결을 끊으면 쓰기가 실패한다. 테스트가 의도한 상황이다.
		}
		finally {
			exchange.close();
		}
	}

	private static void sleep(long millis) {
		if (millis <= 0) {
			return;
		}
		try {
			Thread.sleep(millis);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	private static String key(String method, String path) {
		return method + " " + path;
	}

	private record BodyStub(String key, String bodyContains, Stub stub) {

	}

	private record Stub(int status, String body, long delayMillis) {

	}

	/**
	 * @param path 인코딩된 경로(쿼리 제외)
	 * @param rawQuery 인코딩된 쿼리 문자열. 없으면 {@code null}
	 * @param headers 요청 헤더(이름은 소문자, 같은 이름은 첫 값)
	 */
	public record RecordedRequest(String method, String path, String rawQuery, Map<String, String> headers,
			String body) {

		public String header(String name) {
			return this.headers.get(name.toLowerCase(Locale.ROOT));
		}

		/** 쿼리 변수 하나의 값(URL 디코딩). 없으면 {@code null}. */
		public String queryParam(String name) {
			if (this.rawQuery == null) {
				return null;
			}
			for (String pair : this.rawQuery.split("&")) {
				int eq = pair.indexOf('=');
				String key = (eq < 0) ? pair : pair.substring(0, eq);
				if (URLDecoder.decode(key, StandardCharsets.UTF_8).equals(name)) {
					return (eq < 0) ? "" : URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
				}
			}
			return null;
		}

	}

}
