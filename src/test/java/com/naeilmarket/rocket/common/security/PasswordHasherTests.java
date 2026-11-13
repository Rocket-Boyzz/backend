package com.naeilmarket.rocket.common.security;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.security.crypto.password.PasswordEncoder;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PasswordHasherTests {

	private static final int MAX_CONCURRENT = 2;

	private static final int CALLERS = 6;

	// 동시 수 제한만 볼 때는 대기 상한에 걸리지 않게 넉넉히 둔다.
	private static final Duration LONG_WAIT = Duration.ofSeconds(30);

	@Test
	@DisplayName("동시에 계산하는 해시 수가 설정값을 넘지 않고, 나머지는 기다렸다가 모두 끝난다")
	void limitsConcurrentHashing() throws Exception {
		BlockingEncoder encoder = new BlockingEncoder();
		PasswordHasher hasher = new PasswordHasher(encoder, MAX_CONCURRENT, LONG_WAIT);
		ExecutorService executor = Executors.newFixedThreadPool(CALLERS);
		try {
			List<Future<?>> results = new ArrayList<>();
			for (int i = 0; i < CALLERS; i++) {
				// encode와 matches가 같은 제한을 함께 쓴다.
				results.add((i % 2 == 0) ? executor.submit(() -> hasher.encode("password"))
						: executor.submit(() -> hasher.matches("password", "hash")));
			}
			assertThat(encoder.started.await(5, TimeUnit.SECONDS)).isTrue();
			// 나머지 호출이 들어올 시간을 줘도 계산 중인 수는 설정값 그대로다.
			Thread.sleep(300);
			assertThat(encoder.running.get()).isEqualTo(MAX_CONCURRENT);
			assertThat(encoder.calls.get()).isEqualTo(MAX_CONCURRENT);

			encoder.release.countDown();
			for (Future<?> result : results) {
				result.get(5, TimeUnit.SECONDS);
			}
			assertThat(encoder.calls.get()).isEqualTo(CALLERS);
			assertThat(encoder.maxRunning.get()).isEqualTo(MAX_CONCURRENT);
		}
		finally {
			encoder.release.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	@DisplayName("동시 수 설정이 1보다 작으면 시작하지 않는다")
	void rejectsInvalidLimit() {
		assertThatThrownBy(() -> new PasswordHasher(new BlockingEncoder(), 0, LONG_WAIT))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("자리를 대기 상한 안에 얻지 못하면 TOO_MANY_REQUESTS로 거부하고, 자리가 나면 다시 계산한다")
	void rejectsWhenWaitLimitExceeded() throws Exception {
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		PasswordEncoder holdingEncoder = new PasswordEncoder() {

			@Override
			public String encode(CharSequence rawPassword) {
				entered.countDown();
				try {
					release.await(5, TimeUnit.SECONDS);
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
				return "hash";
			}

			@Override
			public boolean matches(CharSequence rawPassword, String encodedPassword) {
				return true;
			}

		};
		Duration maxWait = Duration.ofMillis(200);
		PasswordHasher hasher = new PasswordHasher(holdingEncoder, 1, maxWait);
		ExecutorService executor = Executors.newSingleThreadExecutor();
		try {
			Future<String> first = executor.submit(() -> hasher.encode("password"));
			assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

			long started = System.nanoTime();
			assertThatThrownBy(() -> hasher.matches("password", "hash")).isInstanceOf(BusinessException.class)
				.extracting((ex) -> ((BusinessException) ex).getErrorCode())
				.isEqualTo(ErrorCode.TOO_MANY_REQUESTS);
			assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThanOrEqualTo(maxWait);

			release.countDown();
			assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo("hash");
			assertThat(hasher.matches("password", "hash")).isTrue();
		}
		finally {
			release.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	@DisplayName("대기 상한이 0 이하이면 시작하지 않는다")
	void rejectsInvalidWait() {
		assertThatThrownBy(() -> new PasswordHasher(new BlockingEncoder(), 1, Duration.ZERO))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("계정이 없어 해시가 없어도 더미 해시와 비교하고 false를 돌려준다")
	void comparesWithDummyHashWhenAccountMissing() {
		RecordingEncoder encoder = new RecordingEncoder();
		PasswordHasher hasher = new PasswordHasher(encoder, MAX_CONCURRENT, LONG_WAIT);

		assertThat(hasher.matchesOrDummy("password", null)).isFalse();
		assertThat(hasher.matchesOrDummy("password", null)).isFalse();

		// 더미 해시는 한 번만 만들고, 비교는 호출마다 한다.
		assertThat(encoder.encodeCalls.get()).isEqualTo(1);
		assertThat(encoder.matchedHashes).containsExactly(RecordingEncoder.DUMMY_HASH, RecordingEncoder.DUMMY_HASH);
	}

	@Test
	@DisplayName("해시가 있으면 그 해시와 비교한 결과를 돌려준다")
	void comparesWithStoredHash() {
		RecordingEncoder encoder = new RecordingEncoder();
		PasswordHasher hasher = new PasswordHasher(encoder, MAX_CONCURRENT, LONG_WAIT);

		assertThat(hasher.matchesOrDummy("password", RecordingEncoder.STORED_HASH)).isTrue();
		assertThat(encoder.encodeCalls.get()).isZero();
		assertThat(encoder.matchedHashes).containsExactly(RecordingEncoder.STORED_HASH);
	}

	/**
	 * 호출을 기록하는 가짜 인코더. matches는 저장된 해시({@link #STORED_HASH})일 때만 true다.
	 */
	private static final class RecordingEncoder implements PasswordEncoder {

		static final String DUMMY_HASH = "dummy-hash";

		static final String STORED_HASH = "stored-hash";

		final AtomicInteger encodeCalls = new AtomicInteger();

		final List<String> matchedHashes = new ArrayList<>();

		@Override
		public String encode(CharSequence rawPassword) {
			this.encodeCalls.incrementAndGet();
			return DUMMY_HASH;
		}

		@Override
		public boolean matches(CharSequence rawPassword, String encodedPassword) {
			this.matchedHashes.add(encodedPassword);
			return STORED_HASH.equals(encodedPassword);
		}

	}

	/**
	 * release가 열릴 때까지 계산을 붙잡고 있는 가짜 인코더. 동시에 계산 중인 수를 센다.
	 */
	private static final class BlockingEncoder implements PasswordEncoder {

		final CountDownLatch started = new CountDownLatch(MAX_CONCURRENT);

		final CountDownLatch release = new CountDownLatch(1);

		final AtomicInteger running = new AtomicInteger();

		final AtomicInteger maxRunning = new AtomicInteger();

		final AtomicInteger calls = new AtomicInteger();

		@Override
		public String encode(CharSequence rawPassword) {
			hold();
			return "hash";
		}

		@Override
		public boolean matches(CharSequence rawPassword, String encodedPassword) {
			hold();
			return true;
		}

		private void hold() {
			this.calls.incrementAndGet();
			int now = this.running.incrementAndGet();
			this.maxRunning.accumulateAndGet(now, Math::max);
			this.started.countDown();
			try {
				this.release.await(5, TimeUnit.SECONDS);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			finally {
				this.running.decrementAndGet();
			}
		}

	}

}
