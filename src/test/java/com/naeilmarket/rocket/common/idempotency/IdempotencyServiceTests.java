package com.naeilmarket.rocket.common.idempotency;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService.Outcome;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link IdempotencyService}를 업무 행 잠금 없이(가상 주문처럼 잠글 행이 없는 작업) PostgreSQL 17에서 확인한다.
 * 같은 키의 동시 요청이 advisory lock만으로 한 번만 실행되는지가 핵심이다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class IdempotencyServiceTests {

	private static final String HASH = IdempotencyService.hash("POST", "/api/v1/virtual-orders", "{\"items\":[]}");

	@Autowired
	private IdempotencyService idempotency;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@Test
	@DisplayName("같은 계정·키로 동시에 8번 실행해도 작업은 한 번만 돌고 모두 같은 resourceId를 받으며 기록은 1건이다")
	void concurrentSameKeyRunsActionOnce() throws Exception {
		AuthenticatedAccount account = consumer();
		String key = "order-" + UUID.randomUUID();
		AtomicInteger runs = new AtomicInteger();

		List<Object> results = runConcurrently(8, () -> inTransaction(account, key, HASH, () -> {
			runs.incrementAndGet();
			// 작업이 길수록 잠금이 없을 때 두 요청이 겹친다. 잠금이 있으면 뒤의 요청은 이 작업이 커밋될 때까지 기다린다.
			sleep(200);
			return UUID.randomUUID();
		}));

		assertThat(runs).hasValue(1);
		assertThat(results).allSatisfy((r) -> assertThat(r).isInstanceOf(Outcome.class));
		List<Outcome> outcomes = results.stream().map(Outcome.class::cast).toList();
		assertThat(outcomes.stream().map(Outcome::resourceId).distinct()).hasSize(1);
		assertThat(outcomes.stream().filter((o) -> !o.replayed())).hasSize(1);
		assertThat(records(account)).isEqualTo(1);
	}

	@Test
	@DisplayName("다른 키는 서로 기다리지 않고 각각 실행된다")
	void differentKeysRunIndependently() throws Exception {
		AuthenticatedAccount account = consumer();
		AtomicInteger runs = new AtomicInteger();

		List<Object> results = runConcurrently(4,
				() -> inTransaction(account, "order-" + UUID.randomUUID(), HASH, () -> {
					runs.incrementAndGet();
					return UUID.randomUUID();
				}));

		assertThat(runs).hasValue(4);
		assertThat(results).allSatisfy((r) -> assertThat(r).isInstanceOfSatisfying(Outcome.class,
				(o) -> assertThat(o.replayed()).isFalse()));
		assertThat(records(account)).isEqualTo(4);
	}

	@Test
	@DisplayName("같은 키로 해시가 다른 요청을 보내면 작업을 실행하지 않고 409 CONFLICT(details 없음)다")
	void sameKeyDifferentHashConflicts() {
		AuthenticatedAccount account = consumer();
		String key = "order-" + UUID.randomUUID();
		AtomicInteger runs = new AtomicInteger();
		inTransaction(account, key, HASH, () -> {
			runs.incrementAndGet();
			return UUID.randomUUID();
		});

		String otherHash = IdempotencyService.hash("POST", "/api/v1/virtual-orders", "{\"items\":[1]}");
		assertThatThrownBy(() -> inTransaction(account, key, otherHash, () -> {
			runs.incrementAndGet();
			return UUID.randomUUID();
		})).isInstanceOfSatisfying(BusinessException.class, (ex) -> {
			assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
			assertThat(ex.getDetails()).isEmpty();
		});
		assertThat(runs).hasValue(1);
		assertThat(records(account)).isEqualTo(1);
	}

	@Test
	@DisplayName("작업이 업무 오류로 실패하면 기록이 남지 않고, 같은 키로 다시 실행하면 작업이 다시 돈다")
	void failedActionLeavesNoRecord() {
		AuthenticatedAccount account = consumer();
		String key = "order-" + UUID.randomUUID();

		assertThatThrownBy(() -> inTransaction(account, key, HASH, () -> {
			throw new BusinessException(ErrorCode.INVALID_INPUT);
		})).isInstanceOf(BusinessException.class);
		assertThat(records(account)).isZero();

		UUID created = UUID.randomUUID();
		Outcome outcome = inTransaction(account, key, HASH, () -> created);
		assertThat(outcome).isEqualTo(new Outcome(created, false));
		assertThat(records(account)).isEqualTo(1);
	}

	@Test
	@DisplayName("트랜잭션 밖에서 부르면 작업을 실행하지 않고 거부한다(작업과 기록이 함께 커밋돼야 한다)")
	void requiresTransaction() {
		AtomicInteger runs = new AtomicInteger();

		assertThatThrownBy(() -> this.idempotency.execute(consumer(), IdempotentRequestType.VIRTUAL_ORDER, "k", HASH,
				() -> {
					runs.incrementAndGet();
					return UUID.randomUUID();
				}))
			.isInstanceOf(IllegalTransactionStateException.class);
		assertThat(runs).hasValue(0);
	}

	private Outcome inTransaction(AuthenticatedAccount account, String key, String hash,
			Supplier<UUID> action) {
		return new TransactionTemplate(this.transactionManager).execute(
				(status) -> this.idempotency.execute(account, IdempotentRequestType.VIRTUAL_ORDER, key, hash, action));
	}

	private int records(AuthenticatedAccount account) {
		return this.jdbc.queryForObject("select count(*) from \"idempotencyRecord\" where \"accountId\" = ?",
				Integer.class, account.id());
	}

	private static AuthenticatedAccount consumer() {
		return new AuthenticatedAccount(UUID.randomUUID(), AccountRole.CONSUMER);
	}

	private static void sleep(long millis) {
		try {
			Thread.sleep(millis);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
	}

	private static List<Object> runConcurrently(int threads, Callable<Object> task) throws Exception {
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Future<Object>> futures = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				futures.add(pool.submit(() -> {
					start.await();
					return task.call();
				}));
			}
			start.countDown();
			List<Object> results = new ArrayList<>();
			for (Future<Object> future : futures) {
				try {
					results.add(future.get(30, TimeUnit.SECONDS));
				}
				catch (ExecutionException ex) {
					results.add(ex.getCause());
				}
			}
			return results;
		}
		finally {
			pool.shutdownNow();
		}
	}

}
