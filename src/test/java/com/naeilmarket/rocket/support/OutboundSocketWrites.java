package com.naeilmarket.rocket.support;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/**
 * 기록 구간(start ~ stop) 동안 JVM의 모든 스레드가 보낸 TCP 송신을 JFR {@code jdk.SocketWrite} 이벤트로 모은다. 제외한
 * 주소(테스트 DB의 IP:포트)로 보낸 송신과 테스트 인프라 스레드(아래)의 송신은 세지 않는다.
 *
 * <p>
 * 모든 스레드를 세는 이유: {@code java.net.http.HttpClient}는 동기 {@code send()}도 실제 송신을 자기 작업 스레드에서 한다. 이
 * 저장소의 외부 HTTP 호출 방식({@code RestClient} + {@code JdkClientHttpRequestFactory})이 이것이라, 요청 스레드만 세면 놓친다.
 *
 * <p>
 * 테스트 인프라 스레드를 빼는 이유(전체 테스트 실행을 JFR로 실측한 결과):
 * <ul>
 * <li>HikariCP 풀 스레드({@code HikariPool-N ...}): 테스트 컨텍스트마다 풀과 DB 컨테이너가 따로 있어 다른 컨텍스트 풀의
 * keepalive(HikariCP 7 기본 2분)가 다른 포트로 나간다. 실행이 길어지면 기록 구간에 들어와 거짓 실패가 난다.</li>
 * <li>Gradle 테스트 워커 통신 스레드({@code /127.0.0.1:57238 to /127.0.0.1:57237 workers Thread 2} 형태): 테스트 시작·표준
 * 출력마다 Gradle 데몬으로 루프백 송신을 보낸다(전체 실행에 2,552건). 이름 형태 전체와 루프백 목적지가 모두 맞을 때만 뺀다.</li>
 * </ul>
 * 대가: 이 이름의 스레드로 나가는 외부 송신은 잡지 못한다. 애플리케이션 코드는 이 이름의 스레드를 만들지 않는다.
 *
 * <p>
 * 잡지 못하는 것: UDP, 기록 구간 밖에서 일어난 비동기 송신, 연결만 하고 보내지 않은 시도. 기록 구간 안에서 다른 테스트 코드가
 * 바깥으로 보낸 송신도 함께 세므로 시나리오는 차례로 실행해야 한다.
 */
public final class OutboundSocketWrites {

	private static final String SOCKET_WRITE = "jdk.SocketWrite";

	/** HikariCP가 만드는 풀 스레드 이름의 접두사(housekeeper, connection adder·closer). */
	private static final String HIKARI_POOL_THREAD_PREFIX = "HikariPool-";

	/** Gradle 테스트 워커 ↔ 데몬 통신 스레드 이름. 예: {@code /127.0.0.1:57238 to /127.0.0.1:57237 workers Thread 2}. */
	private static final Pattern GRADLE_WORKER_THREAD = Pattern
		.compile("/\\S+:\\d+ to /\\S+:\\d+ workers Thread \\d+");

	/** IPv4·IPv6 주소 문자열. 이 형태일 때만 InetAddress로 바꿔서 이름 조회가 일어나지 않게 한다. */
	private static final Pattern IP_LITERAL = Pattern.compile("[0-9A-Fa-f:.%]+");

	private final Recording recording;

	/** 제외할 "IP 문자열:포트". JFR 이벤트의 address는 {@link InetAddress#getHostAddress()} 형식이다. */
	private final Set<String> ignored;

	private OutboundSocketWrites(Recording recording, Set<String> ignored) {
		this.recording = recording;
		this.ignored = ignored;
	}

	/**
	 * 모든 스레드의 송신 기록을 시작한다.
	 * @param ignored 세지 않을 주소(테스트 DB). 호스트 이름은 모든 IP로 풀어서 비교한다
	 */
	public static OutboundSocketWrites start(InetSocketAddress... ignored) throws IOException {
		Set<String> ignoredEndpoints = new HashSet<>();
		for (InetSocketAddress endpoint : ignored) {
			for (InetAddress address : InetAddress.getAllByName(endpoint.getHostString())) {
				ignoredEndpoints.add(key(address.getHostAddress(), endpoint.getPort()));
			}
		}
		Recording recording = new Recording();
		// 기본 임계값(20ms)이면 짧은 송신이 빠지므로 모든 송신을 남긴다.
		recording.enable(SOCKET_WRITE).withThreshold(Duration.ZERO).withoutStackTrace();
		recording.start();
		return new OutboundSocketWrites(recording, ignoredEndpoints);
	}

	/**
	 * 기록을 멈추고, 기록 구간 동안 테스트 인프라가 아닌 스레드가 제외하지 않은 주소로 보낸 송신을 돌려준다. stop은 스레드별
	 * 버퍼를 기록에 비운 뒤 끝나므로 그 전에 끝난 송신은 빠지지 않는다.
	 */
	public List<SocketWrite> stop() throws IOException {
		Path file = Files.createTempFile("outbound-socket-writes", ".jfr");
		try (this.recording) {
			this.recording.stop();
			this.recording.dump(file);
			return RecordingFile.readAllEvents(file)
				.stream()
				.filter((event) -> SOCKET_WRITE.equals(event.getEventType().getName()))
				.map(OutboundSocketWrites::toWrite)
				.filter((write) -> !this.ignored.contains(key(write.address(), write.port())))
				.filter((write) -> !isTestInfrastructure(write))
				.toList();
		}
		finally {
			Files.deleteIfExists(file);
		}
	}

	private static boolean isTestInfrastructure(SocketWrite write) {
		String thread = write.thread();
		if (thread == null) {
			return false;
		}
		if (thread.startsWith(HIKARI_POOL_THREAD_PREFIX)) {
			return true;
		}
		return GRADLE_WORKER_THREAD.matcher(thread).matches() && isLoopback(write.address());
	}

	/**
	 * JFR의 address는 IP 문자열이다. IP 형태가 아니면(빈 값 등) 루프백이 아닌 것으로 보고, 그 송신은 계속 센다.
	 */
	private static boolean isLoopback(String address) {
		if (address == null || !IP_LITERAL.matcher(address).matches()) {
			return false;
		}
		try {
			return InetAddress.getByName(address).isLoopbackAddress();
		}
		catch (IOException ex) {
			// IP 문자열이라 실패하지 않지만, 실패하면 세는 쪽(거짓 통과가 아닌 쪽)으로 둔다.
			return false;
		}
	}

	private static SocketWrite toWrite(RecordedEvent event) {
		String thread = (event.getThread() != null) ? event.getThread().getJavaName() : null;
		return new SocketWrite(thread, event.getString("host"), event.getString("address"), event.getInt("port"),
				event.getLong("bytesWritten"));
	}

	private static String key(String address, int port) {
		return address + ":" + port;
	}

	/**
	 * 송신 한 번. {@code thread}는 보낸 스레드 이름으로, 실패 메시지에서 누가 보냈는지 알려 준다. {@code host}는 연결할 때 쓴
	 * 이름이고 비어 있을 수 있다.
	 */
	public record SocketWrite(String thread, String host, String address, int port, long bytes) {
	}

}
