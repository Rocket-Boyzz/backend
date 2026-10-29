package com.naeilmarket.rocket.common.security;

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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PasswordHasherTests {

	private static final int MAX_CONCURRENT = 2;

	private static final int CALLERS = 6;

	@Test
	@DisplayName("동시에 계산하는 해시 수가 설정값을 넘지 않고, 나머지는 기다렸다가 모두 끝난다")
	void limitsConcurrentHashing() throws Exception {
		BlockingEncoder encoder = new BlockingEncoder();
		PasswordHasher hasher = new PasswordHasher(encoder, MAX_CONCURRENT);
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
		assertThatThrownBy(() -> new PasswordHasher(new BlockingEncoder(), 0))
			.isInstanceOf(IllegalArgumentException.class);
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
