package com.naeilmarket.rocket.support;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.support.OutboundSocketWrites.SocketWrite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * {@link OutboundSocketWrites}가 기록 구간 동안 모든 스레드의 실제 소켓 송신을 잡고, 제외한 주소(DB)와 테스트 인프라
 * 스레드(HikariCP 풀, Gradle 테스트 워커 통신)의 송신만 세지 않는지 확인한다. TC-SHOP-016 "외부 결제 요청은 0건이다"가 항상
 * 참인 확인이 되지 않도록 하는 근거다.
 *
 * <p>
 * 다른 테스트 컨텍스트 풀의 keepalive나 Gradle 워커 통신 같은 배경 송신은 인프라 스레드 규칙으로 빠진다. 이 컨텍스트 DB로 가는
 * 송신은 정확한 송신 목록을 확인하는 테스트에서 DB 주소를 제외해 막는다. DB 송신 확인에 PostgreSQL 컨테이너가 필요해서 API
 * 테스트와 같은 구성(컨텍스트 캐시 공유)으로 띄운다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OutboundSocketWritesTests {

	private static final byte[] PAYLOAD = "payment-request".getBytes(StandardCharsets.UTF_8);

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private PostgreSQLContainer postgres;

	// 기록이 끝난 뒤 이벤트를 놓치지 않는지(flush 시점) 여러 번 돌려 본다.
	@RepeatedTest(5)
	@DisplayName("기록 중 제외하지 않은 주소로 보낸 송신을 잡는다")
	void recordsWriteToOtherEndpoint() throws Exception {
		try (ServerSocket server = localServer()) {
			OutboundSocketWrites recorder = OutboundSocketWrites.start(dbEndpoint());
			send(server);
			List<SocketWrite> writes = recorder.stop();

			assertThat(writes).extracting(SocketWrite::port).containsExactly(server.getLocalPort());
			assertThat(writes).extracting(SocketWrite::bytes).containsExactly((long) PAYLOAD.length);
		}
	}

	@Test
	@DisplayName("RestClient + JdkClientHttpRequestFactory로 보낸 요청을 잡는다(송신은 HttpClient 작업 스레드에서 일어난다)")
	void recordsJdkHttpClientRequest() throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/", (exchange) -> {
			exchange.sendResponseHeaders(204, -1);
			exchange.close();
		});
		server.start();
		try (HttpClient httpClient = HttpClient.newHttpClient()) {
			RestClient client = RestClient.builder()
				.requestFactory(new JdkClientHttpRequestFactory(httpClient))
				.baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
				.build();
			OutboundSocketWrites recorder = OutboundSocketWrites.start(dbEndpoint());
			client.post().uri("/payments").body("payment-request").retrieve().toBodilessEntity();
			List<SocketWrite> writes = recorder.stop();

			assertThat(writes).anySatisfy((write) -> assertThat(write.port()).isEqualTo(server.getAddress().getPort()));
		}
		finally {
			server.stop(0);
		}
	}

	@Test
	@DisplayName("제외한 주소로 보낸 송신은 세지 않고 다른 주소로 보낸 송신만 센다")
	void skipsIgnoredEndpoint() throws Exception {
		try (ServerSocket ignored = localServer(); ServerSocket other = localServer()) {
			OutboundSocketWrites recorder = OutboundSocketWrites.start(dbEndpoint(),
					new InetSocketAddress("localhost", ignored.getLocalPort()));
			send(ignored);
			send(other);
			List<SocketWrite> writes = recorder.stop();

			assertThat(writes).extracting(SocketWrite::port).containsExactly(other.getLocalPort());
		}
	}

	@Test
	@DisplayName("기록을 시작한 스레드가 아닌 다른 스레드의 송신도 센다")
	void countsOtherThreads() throws Exception {
		try (ServerSocket server = localServer()) {
			OutboundSocketWrites recorder = OutboundSocketWrites.start(dbEndpoint());
			Thread sender = Thread.ofPlatform().start(() -> {
				try {
					send(server);
				}
				catch (IOException ex) {
					throw new IllegalStateException(ex);
				}
			});
			sender.join();
			List<SocketWrite> writes = recorder.stop();

			assertThat(writes).extracting(SocketWrite::port).containsExactly(server.getLocalPort());
		}
	}

	/**
	 * 이름은 실측값 형태다. HikariCP 풀 스레드(housekeeper·connection adder 등), Gradle 테스트 워커와 Gradle 데몬 사이의 통신
	 * 스레드.
	 */
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "HikariPool-7 housekeeper", "HikariPool-7:connection-adder",
			"/127.0.0.1:57238 to /127.0.0.1:57237 workers Thread 2" })
	@DisplayName("테스트 인프라 스레드(HikariCP 풀, Gradle 테스트 워커 통신)의 송신은 세지 않는다")
	void skipsInfrastructureThreads(String threadName) throws Exception {
		try (ServerSocket server = localServer()) {
			OutboundSocketWrites recorder = OutboundSocketWrites.start(dbEndpoint());
			sendFrom(threadName, server);
			List<SocketWrite> writes = recorder.stop();

			assertThat(writes).isEmpty();
		}
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "HttpClient-1-Worker-0", "payment-HikariPool-1", "workers Thread 2",
			"/127.0.0.1:57238 to /127.0.0.1:57237 workers Thread 2 payment" })
	@DisplayName("인프라 스레드와 이름이 비슷하지만 형태가 다른 스레드의 송신은 계속 센다")
	void countsLookalikeThreads(String threadName) throws Exception {
		try (ServerSocket server = localServer()) {
			OutboundSocketWrites recorder = OutboundSocketWrites.start(dbEndpoint());
			sendFrom(threadName, server);
			List<SocketWrite> writes = recorder.stop();

			assertThat(writes).extracting(SocketWrite::thread).containsExactly(threadName);
		}
	}

	@Test
	@DisplayName("DB 질의도 소켓 송신으로 잡히고, DB 주소를 제외하면 0건이다")
	void dbWritesAreRecordedUnlessIgnored() throws Exception {
		OutboundSocketWrites all = OutboundSocketWrites.start();
		this.jdbc.queryForObject("select 1", Integer.class);
		List<SocketWrite> withDb = all.stop();

		OutboundSocketWrites withoutDb = OutboundSocketWrites.start(dbEndpoint());
		this.jdbc.queryForObject("select 1", Integer.class);
		List<SocketWrite> outbound = withoutDb.stop();

		// 기록 구간에 다른 송신이 끼어도 흔들리지 않도록 "DB로 간 송신이 있다"만 본다.
		assertThat(withDb).anySatisfy((write) -> assertThat(write.port()).isEqualTo(dbEndpoint().getPort()));
		assertThat(outbound).isEmpty();
	}

	@Test
	@DisplayName("MockMvc로 보낸 가상 주문 요청이 DB에 보낸 송신을 잡고, DB 주소를 제외하면 0건이다")
	void recordsDbWritesOfMockMvcRequest() throws Exception {
		// 토큰의 소비자 계정이 없어도 서비스가 소비자를 DB에서 찾아본 뒤 401을 돌려주므로 DB 송신이 생긴다.
		String token = "Bearer " + this.tokens.issueAccessToken(UUID.randomUUID(), AccountRole.CONSUMER);
		String body = """
				{"purchasePath":"direct","items":[{"productId":"%s","quantity":1}]}""".formatted(UUID.randomUUID());

		OutboundSocketWrites all = OutboundSocketWrites.start();
		this.mvc.perform(post("/api/v1/virtual-orders").header(HttpHeaders.AUTHORIZATION, token)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body));
		List<SocketWrite> withDb = all.stop();

		OutboundSocketWrites withoutDb = OutboundSocketWrites.start(dbEndpoint());
		this.mvc.perform(post("/api/v1/virtual-orders").header(HttpHeaders.AUTHORIZATION, token)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body));
		List<SocketWrite> outbound = withoutDb.stop();

		assertThat(withDb).isNotEmpty()
			.anySatisfy((write) -> assertThat(write.port()).isEqualTo(dbEndpoint().getPort()));
		assertThat(outbound).isEmpty();
	}

	private InetSocketAddress dbEndpoint() {
		return new InetSocketAddress(this.postgres.getHost(), this.postgres.getMappedPort(5432));
	}

	private static ServerSocket localServer() throws IOException {
		// 연결 대기열(backlog)에 들어가면 accept 없이도 연결과 송신이 끝난다.
		return new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
	}

	private static void sendFrom(String threadName, ServerSocket server) throws InterruptedException {
		Thread sender = Thread.ofPlatform().name(threadName).start(() -> {
			try {
				send(server);
			}
			catch (IOException ex) {
				throw new IllegalStateException(ex);
			}
		});
		sender.join();
	}

	private static void send(ServerSocket server) throws IOException {
		try (Socket socket = new Socket(server.getInetAddress(), server.getLocalPort())) {
			OutputStream out = socket.getOutputStream();
			out.write(PAYLOAD);
			out.flush();
		}
	}

}
