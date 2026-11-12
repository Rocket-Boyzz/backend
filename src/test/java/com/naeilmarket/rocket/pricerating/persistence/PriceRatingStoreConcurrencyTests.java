package com.naeilmarket.rocket.pricerating.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.dashboard.MetricsTestData;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-314: {@link PriceRatingStore#insertIfAbsent}가 같은 주문·상품에 동시에 들어온 두 트랜잭션 가운데 하나만 저장하는지를
 * 타이밍에 기대지 않고 확인한다. 첫 트랜잭션이 INSERT한 채 커밋하지 않은 동안 둘째 트랜잭션의 INSERT가 PostgreSQL의 행 잠금
 * 대기({@code pg_stat_activity.wait_event_type = 'Lock'})에 들어간 것을 확인한 뒤 첫 트랜잭션을 커밋하면, 둘째는 예외 없이 빈 값을
 * 돌려주고(on conflict do nothing) 저장된 값은 첫 트랜잭션의 것이다. 먼저 조회하고 넣는 구현이면 둘째 트랜잭션이 첫 트랜잭션을 보지
 * 못해 넣다가 기본 키 위반 예외가 나 이 테스트가 실패한다.
 *
 * <p>
 * TC 시나리오 없음: ROC-314 — 저장 계층의 동시성 확인이라 {@code .feature}로 옮기지 않는다(API 수준 동시 제출은
 * {@code PriceRatingApiTests}).
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PriceRatingStoreConcurrencyTests {

	private static final long WAIT_SECONDS = 30;

	@Autowired
	private PriceRatingStore store;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	@DisplayName("ROC-314: 첫 트랜잭션이 커밋하지 않은 동안 같은 주문·상품을 넣으면 둘째는 잠금을 기다렸다가 예외 없이 빈 값이 되고 저장된 값은 첫 것이다")
	void secondTransactionWaitsAndSkips() throws Exception {
		MetricsTestData data = new MetricsTestData(this.jdbc);
		UUID consumerId = data.insertConsumer();
		TestProduct product = data.insertExistingProduct();
		data.purchase(product, consumerId, Instant.now());
		UUID orderId = this.jdbc.queryForObject("select id from \"virtualOrder\" where \"consumerId\" = ?", UUID.class,
				consumerId);

		TransactionTemplate transaction = new TransactionTemplate(this.transactionManager);
		CountDownLatch firstInserted = new CountDownLatch(1);
		CountDownLatch commitFirst = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<Optional<Instant>> first = pool.submit(() -> transaction.execute((status) -> {
				Optional<Instant> inserted = this.store.insertIfAbsent(orderId, product.id(), "expensive");
				firstInserted.countDown();
				await(commitFirst);
				return inserted;
			}));
			assertThat(firstInserted.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
			Future<Optional<Instant>> second = pool
				.submit(() -> transaction.execute((status) -> this.store.insertIfAbsent(orderId, product.id(), "cheap")));

			// 둘째가 첫 트랜잭션의 행 잠금을 기다리는 중임을 DB에서 확인한다(끝나지 않았다는 사실만으로 대신하지 않는다).
			awaitLockWait();
			assertThat(second.isDone()).isFalse();

			commitFirst.countDown();
			assertThat(first.get(WAIT_SECONDS, TimeUnit.SECONDS)).isPresent();
			assertThat(second.get(WAIT_SECONDS, TimeUnit.SECONDS)).isEmpty();
			assertThat(this.jdbc.queryForList("select rating from \"priceRating\" where \"virtualOrderId\" = ?",
					String.class, orderId))
				.containsExactly("expensive");
			assertThat(this.store.findRating(orderId, product.id())).contains("expensive");
		}
		finally {
			commitFirst.countDown();
			pool.shutdownNow();
		}
	}

	/** priceRating INSERT가 잠금을 기다리는 세션이 생길 때까지 기다린다. */
	private void awaitLockWait() throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
		while (System.nanoTime() < deadline) {
			List<String> waiting = this.jdbc.queryForList("""
					select query from pg_stat_activity
					where wait_event_type = 'Lock' and query like 'insert into "priceRating"%'
					""", String.class);
			if (!waiting.isEmpty()) {
				return;
			}
			Thread.sleep(50);
		}
		throw new AssertionError("둘째 INSERT가 잠금 대기에 들어가지 않았다");
	}

	private static void await(CountDownLatch latch) {
		try {
			if (!latch.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
				throw new AssertionError("첫 트랜잭션을 커밋하라는 신호가 오지 않았다");
			}
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
	}

}
