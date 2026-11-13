package com.naeilmarket.rocket.support;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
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
 * AI 서버({@code /ai/v1/*})를 흉내 내는 로컬 HTTP 서버. JDK 내장 HttpServer라 컨테이너가 필요 없고, 실제 소켓으로 응답하므로
 * 연결 실패·응답 시간 초과·연결 끊김까지 확인할 수 있다.
 *
 * <p>메서드·경로마다 응답(상태·본문·Content-Type·지연)을 정해 두고, 받은 요청(메서드·경로·헤더·본문)을 기록한다. 정하지 않은 경로는
 * 500이다(테스트가 빠뜨린 호출을 눈에 띄게 한다).
 */
public final class FakeAiServer {

	private final HttpServer server;

	private final ExecutorService executor = Executors.newFixedThreadPool(4);

	private final Map<String, Stub> stubs = new ConcurrentHashMap<>();

	/** 요청 본문에 특정 글자가 있을 때만 쓰는 응답. 일반 응답보다 먼저 맞춰 본다. */
	private final List<BodyStub> bodyStubs = new CopyOnWriteArrayList<>();

	private final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();

	private FakeAiServer(HttpServer server) {
		this.server = server;
	}

	public static FakeAiServer start() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
			FakeAiServer fake = new FakeAiServer(server);
			server.createContext("/", fake::handle);
			// 지연 응답을 기다리는 동안 다른 요청도 받도록 스레드를 여럿 둔다.
			server.setExecutor(fake.executor);
			server.start();
			return fake;
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	/** 서버 주소({@code http://127.0.0.1:포트}). 경로는 붙이지 않는다. */
	public String baseUrl() {
		return "http://127.0.0.1:" + this.server.getAddress().getPort();
	}

	/** 서버를 멈추고 응답을 기다리는 중인 스레드(지연 응답 포함)도 바로 끊는다. */
	public void stop() {
		this.server.stop(0);
		this.executor.shutdownNow();
	}

	public void respond(String method, String path, int status, String body) {
		this.stubs.put(key(method, path), new Stub(status, body, "application/json;charset=UTF-8", 0, 0, false, Map.of()));
	}

	/** 응답 헤더를 보내기 전에 지정한 시간 동안 기다린다. */
	public void respondAfter(String method, String path, int status, String body, long delayMillis) {
		this.stubs.put(key(method, path),
				new Stub(status, body, "application/json;charset=UTF-8", delayMillis, 0, false, Map.of()));
	}

	/** 상태·헤더는 바로 보내고 본문은 지정한 시간 뒤에 보낸다. */
	public void respondWithSlowBody(String method, String path, int status, String body, long bodyDelayMillis) {
		this.stubs.put(key(method, path),
				new Stub(status, body, "application/json;charset=UTF-8", 0, bodyDelayMillis, false, Map.of()));
	}

	public void respondWithContentType(String method, String path, int status, String body, String contentType) {
		this.stubs.put(key(method, path), new Stub(status, body, contentType, 0, 0, false, Map.of()));
	}

	/** 응답 헤더를 더해 응답한다(예: 리다이렉트의 {@code Location}). */
	public void respondWithHeaders(String method, String path, int status, String body, Map<String, String> headers) {
		this.stubs.put(key(method, path),
				new Stub(status, body, "application/json;charset=UTF-8", 0, 0, false, Map.copyOf(headers)));
	}

	/** 요청 본문에 {@code bodyContains}가 들어 있을 때만 이 응답을 주고(지연 포함), 아니면 일반 응답을 준다. */
	public void respondWhenBodyContains(String method, String path, String bodyContains, int status, String body,
			long delayMillis) {
		this.bodyStubs.add(new BodyStub(key(method, path), bodyContains,
				new Stub(status, body, "application/json;charset=UTF-8", delayMillis, 0, false, Map.of())));
	}

	/** 요청을 받고도 응답을 쓰지 않은 채 연결을 끊는다. */
	public void dropConnection(String method, String path) {
		this.stubs.put(key(method, path), new Stub(0, "", "", 0, 0, true, Map.of()));
	}

	public List<RecordedRequest> requests() {
		return List.copyOf(this.requests);
	}

	/** 정해 둔 응답과 기록한 요청을 모두 비운다. 여러 테스트가 서버 하나를 함께 쓸 때 테스트마다 부른다. */
	public void reset() {
		this.stubs.clear();
		this.bodyStubs.clear();
		this.requests.clear();
	}

	/** 받은 요청 중 이 메서드·경로인 것. */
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
		Map<String, String> headers = exchange.getRequestHeaders()
			.entrySet()
			.stream()
			.filter((entry) -> !entry.getValue().isEmpty())
			.collect(Collectors.toMap((entry) -> entry.getKey().toLowerCase(Locale.ROOT),
					(entry) -> entry.getValue().get(0), (first, second) -> first));
		this.requests.add(new RecordedRequest(method, path, headers, body));
		Stub stub = this.bodyStubs.stream()
			.filter((candidate) -> candidate.key().equals(key(method, path)) && body.contains(candidate.bodyContains()))
			.map(BodyStub::stub)
			.findFirst()
			.orElseGet(() -> this.stubs.getOrDefault(key(method, path),
					new Stub(500, "{\"unstubbed\":true}", "application/json", 0, 0, false, Map.of())));
		if (stub.drop()) {
			exchange.close();
			return;
		}
		sleep(stub.delayMillis());
		byte[] bytes = stub.body().getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", stub.contentType());
		stub.headers().forEach((name, value) -> exchange.getResponseHeaders().set(name, value));
		try {
			exchange.sendResponseHeaders(stub.status(), (bytes.length == 0) ? -1 : bytes.length);
			if (bytes.length > 0) {
				try (OutputStream out = exchange.getResponseBody()) {
					out.flush();
					sleep(stub.bodyDelayMillis());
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

	private record Stub(int status, String body, String contentType, long delayMillis, long bodyDelayMillis,
			boolean drop, Map<String, String> headers) {

	}

	/**
	 * @param method HTTP 메서드
	 * @param path 인코딩된 경로(쿼리 제외)
	 * @param headers 요청 헤더(이름은 소문자, 같은 이름은 첫 값)
	 * @param body 요청 본문
	 */
	public record RecordedRequest(String method, String path, Map<String, String> headers, String body) {

		public String header(String name) {
			return this.headers.get(name.toLowerCase(Locale.ROOT));
		}

	}

}
