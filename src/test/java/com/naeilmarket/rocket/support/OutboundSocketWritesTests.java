package com.naeilmarket.rocket.support;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.support.OutboundSocketWrites.SocketWrite;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link OutboundSocketWrites}가 실제 소켓 송신을 잡고, 제외한 주소(DB)와 다른 스레드의 송신은 세지 않는지 확인한다.
 * TC-SHOP-016 "외부 결제 요청은 0건이다"가 항상 참인 확인이 되지 않도록 하는 근거다.
 *
 * <p>
 * DB 송신 확인에 PostgreSQL 컨테이너가 필요해서 API 테스트와 같은 구성(컨텍스트 캐시 공유)으로 띄운다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OutboundSocketWritesTests {

	private static final byte[] PAYLOAD = "payment-request".getBytes(StandardCharsets.UTF_8);

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private PostgreSQLContainer postgres;

	// 기록이 끝난 뒤 이벤트를 놓치지 않는지(flush 시점) 여러 번 돌려 본다.
	@RepeatedTest(5)
	@DisplayName("기록 중 이 스레드가 제외하지 않은 주소로 보낸 송신을 잡는다")
	void recordsWriteToOtherEndpoint() throws Exception {
		try (ServerSocket server = localServer()) {
			OutboundSocketWrites recorder = OutboundSocketWrites.start();
			send(server);
			List<SocketWrite> writes = recorder.stop();

			assertThat(writes).isNotEmpty().allSatisfy((write) -> assertThat(write.port()).isEqualTo(server.getLocalPort()));
			assertThat(writes).extracting(SocketWrite::bytes).containsExactly((long) PAYLOAD.length);
		}
	}

	@Test
	@DisplayName("제외한 주소로 보낸 송신은 세지 않고 다른 주소로 보낸 송신만 센다")
	void skipsIgnoredEndpoint() throws Exception {
		try (ServerSocket ignored = localServer(); ServerSocket other = localServer()) {
			OutboundSocketWrites recorder = OutboundSocketWrites
				.start(new InetSocketAddress("localhost", ignored.getLocalPort()));
			send(ignored);
			send(other);
			List<SocketWrite> writes = recorder.stop();

			assertThat(writes).extracting(SocketWrite::port).containsExactly(other.getLocalPort());
		}
	}

	@Test
	@DisplayName("기록을 시작한 스레드가 아닌 다른 스레드의 송신은 세지 않는다")
	void skipsOtherThreads() throws Exception {
		try (ServerSocket server = localServer()) {
			OutboundSocketWrites recorder = OutboundSocketWrites.start();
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

			assertThat(writes).isEmpty();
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

		assertThat(withDb).isNotEmpty()
			.allSatisfy((write) -> assertThat(write.port()).isEqualTo(dbEndpoint().getPort()));
		assertThat(outbound).isEmpty();
	}

	private InetSocketAddress dbEndpoint() {
		return new InetSocketAddress(this.postgres.getHost(), this.postgres.getMappedPort(5432));
	}

	private static ServerSocket localServer() throws IOException {
		// 연결 대기열(backlog)에 들어가면 accept 없이도 연결과 송신이 끝난다.
		return new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
	}

	private static void send(ServerSocket server) throws IOException {
		try (Socket socket = new Socket(server.getInetAddress(), server.getLocalPort())) {
			OutputStream out = socket.getOutputStream();
			out.write(PAYLOAD);
			out.flush();
		}
	}

}
