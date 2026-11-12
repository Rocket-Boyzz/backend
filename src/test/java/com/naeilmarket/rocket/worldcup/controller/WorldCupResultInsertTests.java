package com.naeilmarket.rocket.worldcup.controller;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.consumer.entity.AgeGroup;
import com.naeilmarket.rocket.consumer.entity.Gender;
import com.naeilmarket.rocket.worldcup.entity.NewWorldCupResult;
import com.naeilmarket.rocket.worldcup.persistence.WorldCupResultConstraints;
import com.naeilmarket.rocket.worldcup.persistence.WorldCupResultRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ROC-289 우승 결과 저장소({@link WorldCupResultRepository#insertIfAbsent})를 서비스 없이 PostgreSQL 17(Testcontainers)에서 직접
 * 확인한다. 서비스 앞단의 중복 확인을 거치지 않고 {@code on conflict (id) do nothing}만으로 같은 id가 한 번만 저장되는지, 실제
 * DB가 던지는 제약 위반 예외에서 제약 이름을 가려내는지({@link WorldCupResultConstraints})를 본다.
 *
 * <p>
 * TC 시나리오 없음: ROC-289 — 우승 결과 저장.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class WorldCupResultInsertTests extends WorldCupApiTestBase {

	@Autowired
	private WorldCupResultRepository results;

	@Test
	@DisplayName("ROC-289: 같은 id를 동시에 시작한 insertIfAbsent는 한 번만 넣고 나머지는 false를 돌려준다(on conflict 경로)")
	void concurrentInsertIfAbsentInsertsOnce() throws Exception {
		Company company = company();
		UUID cupId = worldCup(company, "직접 저장 월드컵", 0);
		UUID winner = addEightCandidates(company, cupId).get(0);
		UUID consumerId = consumer();
		UUID resultId = UUID.randomUUID();
		int callers = 4;

		ExecutorService executor = Executors.newFixedThreadPool(callers);
		try {
			CountDownLatch ready = new CountDownLatch(callers);
			CountDownLatch start = new CountDownLatch(1);
			List<Future<Boolean>> futures = new ArrayList<>();
			for (int i = 0; i < callers; i++) {
				futures.add(executor.submit(() -> {
					ready.countDown();
					start.await();
					return this.results.insertIfAbsent(result(resultId, cupId, consumerId, winner));
				}));
			}
			assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
			start.countDown();
			int inserted = 0;
			for (Future<Boolean> future : futures) {
				if (future.get(30, TimeUnit.SECONDS)) {
					inserted++;
				}
			}

			assertThat(inserted).isEqualTo(1);
			assertThat(this.jdbc.queryForObject("select count(*) from \"worldCupResult\" where id = ?", Integer.class,
					resultId))
				.isEqualTo(1);
		}
		finally {
			executor.shutdownNow();
		}
	}

	@Test
	@DisplayName("ROC-289: 우승 상품이 후보가 아니면 DB가 던지는 예외에서 복합 외래 키 이름을 가려낸다")
	void winnerNotCandidateViolationIsRecognized() {
		Company company = company();
		UUID cupId = worldCup(company, "후보 아님 월드컵", 0);
		addEightCandidates(company, cupId);
		UUID notCandidate = existing("후보 아님 " + UUID.randomUUID(), 0);

		assertThatThrownBy(
				() -> this.results.insertIfAbsent(result(UUID.randomUUID(), cupId, consumer(), notCandidate)))
			.isInstanceOfSatisfying(DataIntegrityViolationException.class,
					(ex) -> assertThat(WorldCupResultConstraints.isWinnerNotCandidate(ex)).isTrue());
	}

	@Test
	@DisplayName("ROC-289: 소비자가 없어 나는 외래 키 위반은 후보 오류로 가려내지 않는다")
	void unknownConsumerViolationIsNotWinnerNotCandidate() {
		Company company = company();
		UUID cupId = worldCup(company, "소비자 없음 월드컵", 0);
		UUID winner = addEightCandidates(company, cupId).get(0);

		assertThatThrownBy(
				() -> this.results.insertIfAbsent(result(UUID.randomUUID(), cupId, UUID.randomUUID(), winner)))
			.isInstanceOfSatisfying(DataIntegrityViolationException.class,
					(ex) -> assertThat(WorldCupResultConstraints.isWinnerNotCandidate(ex)).isFalse());
	}

	private static NewWorldCupResult result(UUID id, UUID worldCupId, UUID consumerId, UUID winnerProductId) {
		return new NewWorldCupResult(id, worldCupId, consumerId, winnerProductId, AgeGroup.THIRTIES, Gender.MALE,
				Instant.parse("2026-11-12T05:58:10Z"));
	}

}
