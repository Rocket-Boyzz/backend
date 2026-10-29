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
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * 소셜 로그인 제공자(토큰·사용자 정보 엔드포인트)를 흉내 내는 로컬 HTTP 서버. JDK 내장 HttpServer라 컨테이너가 필요 없고,
 * 실제 소켓으로 응답하므로 연결·읽기 제한 시간까지 확인할 수 있다.
 *
 * <p>경로마다 응답(상태·본문·지연)을 정해 두고, 받은 요청(메서드·헤더·폼 본문)을 기록한다. 정하지 않은 경로는 404다.
 */
public final class FakeOAuthServer {

	private final HttpServer server;

	private final Map<String, Stub> stubs = new ConcurrentHashMap<>();

	private final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();

	private final AtomicInteger abortedResponses = new AtomicInteger();

	private FakeOAuthServer(HttpServer server) {
		this.server = server;
	}

	public static FakeOAuthServer start() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
			FakeOAuthServer fake = new FakeOAuthServer(server);
			server.createContext("/", fake::handle);
			// 지연 응답을 기다리는 동안 다른 요청도 받도록 스레드를 여럿 둔다.
			server.setExecutor(Executors.newFixedThreadPool(4));
			server.start();
			return fake;
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	public String url(String path) {
		return "http://127.0.0.1:" + this.server.getAddress().getPort() + path;
	}

	public void respond(String path, int status, String jsonBody) {
		respond(path, status, jsonBody, 0);
	}

	public void respond(String path, int status, String jsonBody, long delayMillis) {
		this.stubs.put(path, new Stub(status, jsonBody, delayMillis, 0));
	}

	/**
	 * 상태·헤더는 바로 보내고 본문은 지정한 시간 뒤에 보낸다. 본문을 늦게 주는 제공자를 흉내 낸다.
	 */
	public void respondWithSlowBody(String path, int status, String jsonBody, long bodyDelayMillis) {
		this.stubs.put(path, new Stub(status, jsonBody, 0, bodyDelayMillis));
	}

	public void reset() {
		this.stubs.clear();
		this.requests.clear();
	}

	public List<RecordedRequest> requests() {
		return List.copyOf(this.requests);
	}

	public List<RecordedRequest> requestsTo(String path) {
		return this.requests.stream().filter((request) -> request.path().equals(path)).toList();
	}

	private void handle(HttpExchange exchange) throws IOException {
		String body;
		try (InputStream in = exchange.getRequestBody()) {
			body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		String path = exchange.getRequestURI().getPath();
		this.requests.add(new RecordedRequest(exchange.getRequestMethod(), path,
				exchange.getRequestHeaders().getFirst("Authorization"),
				exchange.getRequestHeaders().getFirst("Content-Type"), parseForm(body)));
		Stub stub = this.stubs.getOrDefault(path, new Stub(404, "{\"error\":\"not_found\"}", 0, 0));
		sleep(stub.delayMillis());
		byte[] bytes = stub.body().getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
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
			// 제한 시간이 지나 클라이언트가 먼저 연결을 끊으면 쓰기가 실패한다. 테스트가 의도한 상황이라 횟수만 센다.
			this.abortedResponses.incrementAndGet();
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

	private static Map<String, String> parseForm(String body) {
		if (body.isEmpty()) {
			return Map.of();
		}
		return List.of(body.split("&"))
			.stream()
			.map((pair) -> pair.split("=", 2))
			.collect(Collectors.toMap((pair) -> decode(pair[0]), (pair) -> (pair.length > 1) ? decode(pair[1]) : "",
					(first, second) -> second));
	}

	private static String decode(String value) {
		return URLDecoder.decode(value, StandardCharsets.UTF_8);
	}

	private record Stub(int status, String body, long delayMillis, long bodyDelayMillis) {

	}

	/**
	 * @param method HTTP 메서드
	 * @param path 경로
	 * @param authorization Authorization 헤더
	 * @param contentType Content-Type 헤더
	 * @param form 폼 본문(application/x-www-form-urlencoded)을 푼 값
	 */
	public record RecordedRequest(String method, String path, String authorization, String contentType,
			Map<String, String> form) {

	}

}
