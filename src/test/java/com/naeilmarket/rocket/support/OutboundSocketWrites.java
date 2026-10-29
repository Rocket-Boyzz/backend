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

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

/**
 * 기록을 시작한 스레드가 바깥으로 보낸 TCP 송신을 JFR {@code jdk.SocketWrite} 이벤트로 모은다. 제외한 주소(예: 테스트
 * DB)로 보낸 송신은 세지 않는다.
 *
 * <p>
 * HTTP 클라이언트 종류(JDK·Apache·S3 SDK 등)와 상관없이 {@code java.net.Socket}·{@code SocketChannel} 송신을 잡는다.
 * MockMvc 요청은 소켓을 쓰지 않으므로, 요청을 처리하는 동안 같은 스레드에서 일어난 송신은 서버가 바깥으로 보낸 것이다.
 *
 * <p>
 * 잡지 못하는 것: 다른 스레드의 비동기 송신, UDP, 연결만 하고 보내지 않은 시도.
 */
public final class OutboundSocketWrites {

	private static final String SOCKET_WRITE = "jdk.SocketWrite";

	private final Recording recording;

	private final long threadId;

	/** 제외할 "IP 문자열:포트". JFR 이벤트의 address는 {@link InetAddress#getHostAddress()} 형식이다. */
	private final Set<String> ignored;

	private OutboundSocketWrites(Recording recording, long threadId, Set<String> ignored) {
		this.recording = recording;
		this.threadId = threadId;
		this.ignored = ignored;
	}

	/**
	 * 지금 스레드의 송신 기록을 시작한다.
	 * @param ignored 세지 않을 주소. 호스트 이름은 모든 IP로 풀어서 비교한다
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
		return new OutboundSocketWrites(recording, Thread.currentThread().threadId(), ignoredEndpoints);
	}

	/**
	 * 기록을 멈추고 시작한 스레드가 제외하지 않은 주소로 보낸 송신을 돌려준다. stop은 스레드별 버퍼를 기록에 비운 뒤
	 * 끝나므로 그 전에 끝난 송신은 빠지지 않는다.
	 */
	public List<SocketWrite> stop() throws IOException {
		Path file = Files.createTempFile("outbound-socket-writes", ".jfr");
		try (this.recording) {
			this.recording.stop();
			this.recording.dump(file);
			return RecordingFile.readAllEvents(file)
				.stream()
				.filter((event) -> SOCKET_WRITE.equals(event.getEventType().getName()))
				.filter(this::fromRecordingThread)
				.map(OutboundSocketWrites::toWrite)
				.filter((write) -> !this.ignored.contains(key(write.address(), write.port())))
				.toList();
		}
		finally {
			Files.deleteIfExists(file);
		}
	}

	private boolean fromRecordingThread(RecordedEvent event) {
		RecordedThread thread = event.getThread();
		return thread != null && thread.getJavaThreadId() == this.threadId;
	}

	private static SocketWrite toWrite(RecordedEvent event) {
		return new SocketWrite(event.getString("host"), event.getString("address"), event.getInt("port"),
				event.getLong("bytesWritten"));
	}

	private static String key(String address, int port) {
		return address + ":" + port;
	}

	/**
	 * 송신 한 번. {@code host}는 연결할 때 쓴 이름이고 비어 있을 수 있다.
	 */
	public record SocketWrite(String host, String address, int port, long bytes) {
	}

}
