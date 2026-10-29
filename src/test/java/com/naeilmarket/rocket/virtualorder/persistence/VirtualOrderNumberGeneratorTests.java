package com.naeilmarket.rocket.virtualorder.persistence;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import com.naeilmarket.rocket.TestcontainersConfiguration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * 주문번호(yyyyMMdd-NNNNNN) 생성 규칙을 PostgreSQL 17(Testcontainers)에서 확인한다.
 *
 * <p>
 * 다른 테스트가 오늘 날짜로 주문을 넣으므로, 여기서는 테스트마다 다른 먼 미래 날짜를 써서 그날 순번을 직접 확인한다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class VirtualOrderNumberGeneratorTests {

	@Autowired
	private VirtualOrderNumberGenerator generator;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private TransactionTemplate transactions;

	@Test
	@DisplayName("그날 첫 주문은 000001이고, 이후에는 그날 마지막 번호 + 1이다")
	void sequenceStartsAtOneAndIncrements() {
		Instant orderedAt = Instant.parse("2101-03-04T03:00:00Z");

		String first = nextAndInsert(orderedAt);
		String second = nextAndInsert(orderedAt.plusSeconds(60));

		assertThat(first).isEqualTo("21010304-000001");
		assertThat(second).isEqualTo("21010304-000002");
	}

	@Test
	@DisplayName("날짜가 바뀌면 다시 000001부터이고, 다른 날의 번호는 그날 순번에 영향이 없다")
	void sequenceRestartsEachDay() {
		UUID consumerId = insertConsumer();
		insertOrder("21020506-000987", consumerId);

		assertThat(nextAndInsert(Instant.parse("2102-05-07T03:00:00Z"))).isEqualTo("21020507-000001");
		assertThat(nextAndInsert(Instant.parse("2102-05-06T03:00:00Z"))).isEqualTo("21020506-000988");
		assertThat(nextAndInsert(Instant.parse("2102-05-05T03:00:00Z"))).isEqualTo("21020505-000001");
	}

	@Test
	@DisplayName("날짜는 한국 시간 기준이다. UTC 15시(한국 자정)부터 다음 날 번호를 쓴다")
	void usesKoreanDate() {
		assertThat(nextAndInsert(Instant.parse("2103-07-08T14:59:59.999999Z"))).isEqualTo("21030708-000001");
		assertThat(nextAndInsert(Instant.parse("2103-07-08T15:00:00Z"))).isEqualTo("21030709-000001");
		assertThat(nextAndInsert(Instant.parse("2103-07-07T15:00:00Z"))).isEqualTo("21030708-000002");
	}

	@Test
	@DisplayName("같은 날 번호를 받는 다른 트랜잭션은 앞 트랜잭션이 끝날 때까지 기다렸다가 그다음 번호를 받는다")
	void concurrentTransactionsWaitForEachOther() throws Exception {
		Instant orderedAt = Instant.parse("2104-09-10T03:00:00Z");
		UUID consumerId = insertConsumer();
		CountDownLatch firstHasNumber = new CountDownLatch(1);
		CountDownLatch releaseFirst = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			CompletableFuture<String> first = CompletableFuture.supplyAsync(() -> this.transactions.execute((status) -> {
				String orderNo = this.generator.next(orderedAt);
				firstHasNumber.countDown();
				await(releaseFirst);
				insertOrder(orderNo, consumerId);
				return orderNo;
			}), executor);
			assertThat(firstHasNumber.await(10, TimeUnit.SECONDS)).isTrue();

			CompletableFuture<String> second = CompletableFuture.supplyAsync(
					() -> this.transactions.execute((status) -> insertAndReturn(this.generator.next(orderedAt), consumerId)),
					executor);
			// 앞 트랜잭션이 잠금을 쥐고 있는 동안 뒤 트랜잭션은 번호를 받지 못한다.
			Thread.sleep(500);
			assertThat(second).isNotDone();

			releaseFirst.countDown();
			assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo("21040910-000001");
			assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo("21040910-000002");
		}
		finally {
			releaseFirst.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	@DisplayName("트랜잭션 밖에서 부르면 잠금이 의미가 없으므로 거부한다")
	void requiresTransaction() {
		assertThatExceptionOfType(IllegalTransactionStateException.class)
			.isThrownBy(() -> this.generator.next(Instant.parse("2105-01-01T00:00:00Z")));
	}

	/** 한 트랜잭션에서 번호를 받고 그 번호로 주문을 넣는다. */
	private String nextAndInsert(Instant orderedAt) {
		UUID consumerId = insertConsumer();
		return this.transactions.execute((status) -> insertAndReturn(this.generator.next(orderedAt), consumerId));
	}

	private String insertAndReturn(String orderNo, UUID consumerId) {
		insertOrder(orderNo, consumerId);
		return orderNo;
	}

	private void insertOrder(String orderNo, UUID consumerId) {
		this.jdbc.update("""
				insert into "virtualOrder" ("orderNo", "consumerId", "purchasePath", "totalAmount")
				values (?, ?, 'direct', 1000)""", orderNo, consumerId);
	}

	private UUID insertConsumer() {
		return this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender) values (?, '30대', '남') returning id""", UUID.class,
				"소비자-" + UUID.randomUUID());
	}

	private static void await(CountDownLatch latch) {
		try {
			assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
	}

}
