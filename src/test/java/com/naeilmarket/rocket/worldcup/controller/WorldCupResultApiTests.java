package com.naeilmarket.rocket.worldcup.controller;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.event.entity.BehaviorEventType;
import com.naeilmarket.rocket.worldcup.persistence.CompanyWorldCupQuery;
import com.naeilmarket.rocket.worldcup.service.WorldCupResultService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * ROC-289 소비자 우승 결과 저장 {@code POST /world-cups/{worldCupId}/results}(공통 ADR-070 제안, 공통 ADR-026, ADR
 * 2026-11-12-consumer-world-cup-api)를 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 *
 * <p>
 * TC 시나리오 없음: ROC-289 — 우승 결과 저장.
 *
 * <p>
 * 월드컵·후보·소비자는 테스트마다 새로 만들고 결과 id도 매번 새로 만들어 다른 테스트 데이터와 섞이지 않게 한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class WorldCupResultApiTests extends WorldCupApiTestBase {

	private static final String WORLD_CUPS = "/api/v1/world-cups";

	private static final String OCCURRED_AT = "2026-11-12T05:58:10Z";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	private WorldCupResultService resultService;

	@Autowired
	private CompanyWorldCupQuery worldCups;

	@Autowired
	private PlatformTransactionManager transactionManager;

	// ===== 권한·소비자 상태 =====

	@Test
	@DisplayName("ROC-289: 토큰이 없으면 401 UNAUTHORIZED이고 저장하지 않는다")
	void withoutTokenIsUnauthorized() throws Exception {
		Cup cup = cup();
		UUID resultId = UUID.randomUUID();

		MvcResult result = this.mvc
			.perform(post(WORLD_CUPS + "/" + cup.id() + "/results").contentType(MediaType.APPLICATION_JSON)
				.content(json(resultId, cup.winner(), OCCURRED_AT)))
			.andReturn();

		assertError(result, 401, "UNAUTHORIZED");
		assertThat(resultCount(resultId)).isZero();
	}

	@ParameterizedTest(name = "{0} 토큰은 403 CONSUMER_ONLY")
	@ValueSource(strings = { "COMPANY", "OPERATOR" })
	@DisplayName("ROC-289: 소비자가 아닌 계정은 403 CONSUMER_ONLY이고 결과를 저장하지 않는다")
	void nonConsumerIsForbidden(String role) throws Exception {
		Cup cup = cup();
		UUID resultId = UUID.randomUUID();

		MvcResult result = this.mvc
			.perform(as(post(WORLD_CUPS + "/" + cup.id() + "/results").contentType(MediaType.APPLICATION_JSON)
				.content(json(resultId, cup.winner(), OCCURRED_AT)), UUID.randomUUID(), AccountRole.valueOf(role)))
			.andReturn();

		assertError(result, 403, "CONSUMER_ONLY");
		assertThat(resultCount(resultId)).isZero();
	}

	@Test
	@DisplayName("ROC-289: 탈퇴한 소비자의 남은 토큰은 403 ACCOUNT_WITHDRAWN이고, 잘못된 본문보다 먼저 확인한다")
	void withdrawnConsumerIsForbidden() throws Exception {
		Cup cup = cup();
		UUID withdrawn = consumer();
		this.jdbc.update("update consumer set status = 'withdrawn' where id = ?", withdrawn);
		UUID resultId = UUID.randomUUID();

		assertError(submit(withdrawn, cup.id(), json(resultId, cup.winner(), OCCURRED_AT)).andReturn(), 403,
				"ACCOUNT_WITHDRAWN");
		assertError(submit(withdrawn, cup.id(), "{}").andReturn(), 403, "ACCOUNT_WITHDRAWN");
		assertThat(resultCount(resultId)).isZero();
	}

	@Test
	@DisplayName("ROC-289: 토큰의 소비자 계정이 없으면 401 UNAUTHORIZED")
	void unknownConsumerIsUnauthorized() throws Exception {
		Cup cup = cup();

		assertError(submit(UUID.randomUUID(), cup.id(), json(UUID.randomUUID(), cup.winner(), OCCURRED_AT))
			.andReturn(), 401, "UNAUTHORIZED");
	}

	// ===== 성공 =====

	@Test
	@DisplayName("ROC-289: 새 결과는 202 { saved: [id], duplicates: [] }이고 서버가 채운 값과 함께 한 행으로 저장된다")
	void savesResult() throws Exception {
		Cup cup = cup();
		UUID consumerId = consumer();
		UUID resultId = UUID.randomUUID();

		MvcResult result = submit(consumerId, cup.id(), json(resultId, cup.winner(), OCCURRED_AT)).andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(202);
		String body = body(result);
		assertThat((Map<String, Object>) JsonPath.read(body, "$")).containsOnlyKeys("saved", "duplicates");
		assertThat((List<String>) JsonPath.read(body, "$.saved")).containsExactly(resultId.toString());
		assertThat((List<String>) JsonPath.read(body, "$.duplicates")).isEmpty();

		Map<String, Object> row = row(resultId);
		assertThat(row).containsEntry("worldCupId", cup.id())
			.containsEntry("consumerId", consumerId)
			.containsEntry("winnerProductId", cup.winner())
			.containsEntry("ageGroup", "30대")
			.containsEntry("gender", "남");
		assertThat(instant(resultId, "occurredAt")).isEqualTo(Instant.parse(OCCURRED_AT));
		assertThat(instant(resultId, "receivedAt")).isNotNull();
		assertThat(resultCount(resultId)).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-289: consumerId·ageGroup·gender·receivedAt은 클라이언트가 보내도 읽지 않고 토큰의 소비자와 DB 시각으로 채운다")
	void ignoresClientProvidedServerValues() throws Exception {
		Cup cup = cup();
		UUID consumerId = consumer();
		UUID otherConsumer = consumer();
		UUID resultId = UUID.randomUUID();
		Map<String, Object> request = request(resultId, cup.winner(), OCCURRED_AT);
		request.put("consumerId", otherConsumer.toString());
		request.put("ageGroup", "10대");
		request.put("gender", "여");
		request.put("receivedAt", "2000-01-01T00:00:00Z");

		assertThat(submit(consumerId, cup.id(), JSON.writeValueAsString(request)).andReturn().getResponse().getStatus())
			.isEqualTo(202);

		Map<String, Object> row = row(resultId);
		assertThat(row).containsEntry("consumerId", consumerId)
			.containsEntry("ageGroup", "30대")
			.containsEntry("gender", "남");
		assertThat(instant(resultId, "receivedAt")).isAfter(Instant.parse("2026-01-01T00:00:00Z"));
	}

	@Test
	@DisplayName("ROC-289: occurredAt은 미래 시각도 받는다(행동 이벤트와 같다)이고 오프셋은 같은 시각으로 저장한다")
	void acceptsFutureAndOffsetOccurredAt() throws Exception {
		Cup cup = cup();
		UUID consumerId = consumer();
		UUID future = UUID.randomUUID();
		UUID offset = UUID.randomUUID();

		assertThat(submit(consumerId, cup.id(), json(future, cup.winner(), "2099-01-01T00:00:00Z")).andReturn()
			.getResponse()
			.getStatus()).isEqualTo(202);
		assertThat(submit(consumerId, cup.id(), json(offset, cup.winner(), "2026-11-12T14:58:10+09:00")).andReturn()
			.getResponse()
			.getStatus()).isEqualTo(202);

		assertThat(instant(future, "occurredAt"))
			.isEqualTo(Instant.parse("2099-01-01T00:00:00Z"));
		assertThat(instant(offset, "occurredAt")).isEqualTo(Instant.parse(OCCURRED_AT));
	}

	@Test
	@DisplayName("ROC-289: 같은 소비자가 같은 월드컵을 여러 번 마쳐도 id가 다르면 각각 저장한다")
	void sameConsumerCanFinishTwice() throws Exception {
		Cup cup = cup();
		UUID consumerId = consumer();

		submit(consumerId, cup.id(), json(UUID.randomUUID(), cup.winner(), OCCURRED_AT));
		submit(consumerId, cup.id(), json(UUID.randomUUID(), cup.candidates().get(1), OCCURRED_AT));

		assertThat(this.jdbc.queryForObject("select count(*) from \"worldCupResult\" where \"worldCupId\" = ?",
				Integer.class, cup.id()))
			.isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-289: id는 대소문자를 구분하지 않아 대문자로 보낸 id를 소문자로 같은 id로 다시 보내면 duplicates다")
	void idIsCaseInsensitive() throws Exception {
		Cup cup = cup();
		UUID consumerId = consumer();
		UUID resultId = UUID.randomUUID();

		MvcResult first = submit(consumerId, cup.id(), json(resultId.toString().toUpperCase(), cup.winner().toString(),
				OCCURRED_AT)).andReturn();
		MvcResult again = submit(consumerId, cup.id(), json(resultId, cup.winner(), OCCURRED_AT)).andReturn();

		assertThat((List<String>) JsonPath.read(body(first), "$.saved")).containsExactly(resultId.toString());
		assertThat((List<String>) JsonPath.read(body(again), "$.duplicates")).containsExactly(resultId.toString());
		assertThat(resultCount(resultId)).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-289: 후보 상품이 내려가(hidden) 있어도 월드컵이 열려 있으면 그 상품을 우승으로 저장한다")
	void hiddenWinnerCandidateIsAccepted() throws Exception {
		Cup cup = cup();
		this.jdbc.update("update product set status = 'hidden', \"hiddenAt\" = now() where id = ?", cup.winner());
		UUID resultId = UUID.randomUUID();

		assertThat(submit(consumer(), cup.id(), json(resultId, cup.winner(), OCCURRED_AT)).andReturn()
			.getResponse()
			.getStatus()).isEqualTo(202);
		assertThat(resultCount(resultId)).isEqualTo(1);
	}

	// ===== 중복(공통 ADR-026) =====

	@Test
	@DisplayName("ROC-289: 같은 id를 다시 보내면 202 { saved: [], duplicates: [id] }이고 처음 값을 바꾸지 않는다(내용은 비교하지 않는다)")
	void sameIdIsDuplicateAndKeepsFirstValue() throws Exception {
		Cup cup = cup();
		UUID consumerId = consumer();
		UUID resultId = UUID.randomUUID();
		submit(consumerId, cup.id(), json(resultId, cup.winner(), OCCURRED_AT));

		// 우승 상품·시각이 달라도 id가 같으면 중복이다.
		MvcResult again = submit(consumerId, cup.id(), json(resultId, cup.candidates().get(1), "2026-11-13T00:00:00Z"))
			.andReturn();

		assertThat(again.getResponse().getStatus()).isEqualTo(202);
		assertThat((List<String>) JsonPath.read(body(again), "$.saved")).isEmpty();
		assertThat((List<String>) JsonPath.read(body(again), "$.duplicates")).containsExactly(resultId.toString());
		assertThat(resultCount(resultId)).isEqualTo(1);
		assertThat(row(resultId)).containsEntry("winnerProductId", cup.winner());
		assertThat(instant(resultId, "occurredAt"))
			.isEqualTo(Instant.parse(OCCURRED_AT));
	}

	@Test
	@DisplayName("ROC-289: 다른 월드컵에 같은 id를 보내도 duplicates이고 처음 행(처음 월드컵)을 바꾸지 않는다")
	void sameIdOnAnotherWorldCupIsDuplicate() throws Exception {
		Cup first = cup();
		Cup second = cup();
		UUID consumerId = consumer();
		UUID resultId = UUID.randomUUID();
		submit(consumerId, first.id(), json(resultId, first.winner(), OCCURRED_AT));

		MvcResult again = submit(consumerId, second.id(), json(resultId, second.winner(), OCCURRED_AT)).andReturn();

		assertThat(again.getResponse().getStatus()).isEqualTo(202);
		assertThat((List<String>) JsonPath.read(body(again), "$.duplicates")).containsExactly(resultId.toString());
		assertThat(row(resultId)).containsEntry("worldCupId", first.id());
		assertThat(resultCount(resultId)).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-289: 다른 소비자가 같은 id를 보내도 duplicates이고 처음 소비자의 행을 바꾸지 않는다")
	void sameIdFromAnotherConsumerIsDuplicate() throws Exception {
		Cup cup = cup();
		UUID firstConsumer = consumer();
		UUID resultId = UUID.randomUUID();
		submit(firstConsumer, cup.id(), json(resultId, cup.winner(), OCCURRED_AT));

		MvcResult again = submit(consumer(), cup.id(), json(resultId, cup.winner(), OCCURRED_AT)).andReturn();

		assertThat((List<String>) JsonPath.read(body(again), "$.duplicates")).containsExactly(resultId.toString());
		assertThat(row(resultId)).containsEntry("consumerId", firstConsumer);
	}

	@Test
	@DisplayName("ROC-289: 이미 저장된 id인데 월드컵이 지금 닫혀 있어도 202 duplicates다(재시도 안전성, 중복 판정이 먼저)")
	void alreadySavedIdOnClosedWorldCupIsDuplicate() throws Exception {
		Cup cup = cup();
		UUID consumerId = consumer();
		UUID resultId = UUID.randomUUID();
		submit(consumerId, cup.id(), json(resultId, cup.winner(), OCCURRED_AT));
		this.jdbc.update("update \"worldCup\" set status = 'closed', \"closedAt\" = now() where id = ?", cup.id());

		MvcResult again = submit(consumerId, cup.id(), json(resultId, cup.winner(), OCCURRED_AT)).andReturn();

		assertThat(again.getResponse().getStatus()).isEqualTo(202);
		assertThat((List<String>) JsonPath.read(body(again), "$.duplicates")).containsExactly(resultId.toString());
		// 같은 닫힌 월드컵에 새 id를 보내면 409다.
		assertError(submit(consumerId, cup.id(), json(UUID.randomUUID(), cup.winner(), OCCURRED_AT)).andReturn(), 409,
				"WORLD_CUP_CLOSED");
	}

	@Test
	@DisplayName("ROC-289: 이미 저장된 id는 월드컵이 없는 경로로 다시 보내도 duplicates이고, 새 id는 404다")
	void alreadySavedIdOnUnknownWorldCupIsDuplicate() throws Exception {
		Cup cup = cup();
		UUID consumerId = consumer();
		UUID resultId = UUID.randomUUID();
		submit(consumerId, cup.id(), json(resultId, cup.winner(), OCCURRED_AT));
		UUID unknownCup = UUID.randomUUID();

		MvcResult again = submit(consumerId, unknownCup, json(resultId, cup.winner(), OCCURRED_AT)).andReturn();

		assertThat(again.getResponse().getStatus()).isEqualTo(202);
		assertThat((List<String>) JsonPath.read(body(again), "$.duplicates")).containsExactly(resultId.toString());
		assertError(submit(consumerId, unknownCup, json(UUID.randomUUID(), cup.winner(), OCCURRED_AT)).andReturn(),
				404, "WORLD_CUP_NOT_FOUND");
	}

	@Test
	@DisplayName("ROC-289: 같은 id를 동시에 시작한 4개 요청은 한 번만 저장하고 나머지는 duplicates다")
	void concurrentSameIdSavesOnce() throws Exception {
		Cup cup = cup();
		UUID consumerId = consumer();
		UUID resultId = UUID.randomUUID();
		String body = json(resultId, cup.winner(), OCCURRED_AT);
		int requests = 4;

		ExecutorService executor = Executors.newFixedThreadPool(requests);
		try {
			// 모든 요청이 준비된 뒤에 한꺼번에 시작해 같은 id가 실제로 겹쳐 들어오게 한다.
			CountDownLatch ready = new CountDownLatch(requests);
			CountDownLatch start = new CountDownLatch(1);
			List<Future<MvcResult>> futures = new ArrayList<>();
			for (int i = 0; i < requests; i++) {
				futures.add(executor.submit(() -> {
					ready.countDown();
					start.await();
					return submit(consumerId, cup.id(), body).andReturn();
				}));
			}
			assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
			start.countDown();
			int saved = 0;
			int duplicates = 0;
			for (Future<MvcResult> future : futures) {
				MvcResult result = future.get(30, TimeUnit.SECONDS);
				assertThat(result.getResponse().getStatus()).isEqualTo(202);
				saved += ((List<?>) JsonPath.read(body(result), "$.saved")).size();
				duplicates += ((List<?>) JsonPath.read(body(result), "$.duplicates")).size();
			}
			assertThat(saved).isEqualTo(1);
			assertThat(duplicates).isEqualTo(requests - 1);
			assertThat(resultCount(resultId)).isEqualTo(1);
		}
		finally {
			executor.shutdownNow();
		}
	}

	@Test
	@DisplayName("ROC-289: 결과를 저장하는 중(커밋 전)에는 월드컵 닫기가 저장이 끝나기를 기다리므로 닫힌 뒤에 저장되는 결과는 없다")
	void closeWaitsForSaveInProgress() throws Exception {
		Cup cup = cup();
		UUID consumerId = consumer();
		UUID resultId = UUID.randomUUID();
		AuthenticatedAccount account = new AuthenticatedAccount(consumerId, AccountRole.CONSUMER);
		JsonNode request = JSON.readTree(json(resultId, cup.winner(), OCCURRED_AT));
		TransactionTemplate tx = new TransactionTemplate(this.transactionManager);
		CountDownLatch saved = new CountDownLatch(1);
		CountDownLatch commit = new CountDownLatch(1);

		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			// 저장 트랜잭션: 월드컵을 for share로 읽고 결과를 넣은 뒤 커밋하지 않고 기다린다.
			Future<?> saver = executor.submit(() -> tx.executeWithoutResult((status) -> {
				this.resultService.submit(account, cup.id().toString(), request);
				saved.countDown();
				awaitQuietly(commit);
			}));
			assertThat(saved.await(10, TimeUnit.SECONDS)).isTrue();

			Future<Boolean> closer = executor.submit(() -> this.worldCups.close(cup.id()));

			// 저장이 끝나기 전에는 닫기가 끝나지 않고 월드컵은 진행 중으로 남는다.
			assertThatThrownBy(() -> closer.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
			assertThat(worldCupStatus(cup.id())).isEqualTo("open");

			commit.countDown();
			saver.get(10, TimeUnit.SECONDS);
			assertThat(closer.get(10, TimeUnit.SECONDS)).isTrue();
			assertThat(worldCupStatus(cup.id())).isEqualTo("closed");
			assertThat(resultCount(resultId)).isEqualTo(1);
			assertThat(instant(resultId, "receivedAt")).isBeforeOrEqualTo(closedAt(cup.id()));
		}
		finally {
			commit.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	@DisplayName("ROC-289: 월드컵을 닫는 중(커밋 전)에 들어온 새 결과는 닫기가 끝나기를 기다렸다가 409 WORLD_CUP_CLOSED이고 저장되지 않는다")
	void saveWaitsForCloseInProgress() throws Exception {
		Cup cup = cup();
		UUID consumerId = consumer();
		UUID resultId = UUID.randomUUID();
		TransactionTemplate tx = new TransactionTemplate(this.transactionManager);
		CountDownLatch closing = new CountDownLatch(1);
		CountDownLatch commit = new CountDownLatch(1);

		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<?> closer = executor.submit(() -> tx.executeWithoutResult((status) -> {
				this.worldCups.close(cup.id());
				closing.countDown();
				awaitQuietly(commit);
			}));
			assertThat(closing.await(10, TimeUnit.SECONDS)).isTrue();

			Future<MvcResult> saver = executor
				.submit(() -> submit(consumerId, cup.id(), json(resultId, cup.winner(), OCCURRED_AT)).andReturn());

			// 닫기가 끝나기 전에는 저장 요청이 월드컵 상태를 읽지 못하고 기다린다(닫히기 전의 "진행 중"을 읽어 저장하지 않는다).
			assertThatThrownBy(() -> saver.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);

			commit.countDown();
			closer.get(10, TimeUnit.SECONDS);
			assertError(saver.get(10, TimeUnit.SECONDS), 409, "WORLD_CUP_CLOSED");
			assertThat(resultCount(resultId)).isZero();
		}
		finally {
			commit.countDown();
			executor.shutdownNow();
		}
	}

	// ===== 월드컵·후보 확인 =====

	@Test
	@DisplayName("ROC-289: 없는 월드컵은 404 WORLD_CUP_NOT_FOUND이고 저장하지 않는다")
	void unknownWorldCupIsNotFound() throws Exception {
		Cup cup = cup();
		UUID resultId = UUID.randomUUID();

		assertError(submit(consumer(), UUID.randomUUID(), json(resultId, cup.winner(), OCCURRED_AT)).andReturn(), 404,
				"WORLD_CUP_NOT_FOUND");
		assertThat(resultCount(resultId)).isZero();
	}

	@Test
	@DisplayName("ROC-289: 닫힌 월드컵은 409 WORLD_CUP_CLOSED이고 저장하지 않는다")
	void closedWorldCupIsConflict() throws Exception {
		Cup cup = cup();
		this.jdbc.update("update \"worldCup\" set status = 'closed', \"closedAt\" = now() where id = ?", cup.id());
		UUID resultId = UUID.randomUUID();

		assertError(submit(consumer(), cup.id(), json(resultId, cup.winner(), OCCURRED_AT)).andReturn(), 409,
				"WORLD_CUP_CLOSED");
		assertThat(resultCount(resultId)).isZero();
	}

	@Test
	@DisplayName("ROC-289: 이 월드컵의 후보가 아닌 상품은 400 INVALID_INPUT(fields winnerProductId)이고 저장하지 않는다")
	void winnerMustBeCandidateOfThisWorldCup() throws Exception {
		Cup cup = cup();
		Cup other = cup();
		UUID notCandidate = existing("후보 아님 " + UUID.randomUUID(), 0);
		UUID consumerId = consumer();

		for (UUID winner : List.of(other.winner(), notCandidate, UUID.randomUUID())) {
			UUID resultId = UUID.randomUUID();
			MvcResult result = submit(consumerId, cup.id(), json(resultId, winner, OCCURRED_AT)).andReturn();

			assertError(result, 400, "INVALID_INPUT");
			assertThat(fieldNames(result)).containsExactly("winnerProductId");
			assertThat(resultCount(resultId)).isZero();
		}
	}

	@Test
	@DisplayName("ROC-289: 판정 순서는 닫힘 409가 후보 아님 400보다 먼저, 404가 둘보다 먼저다")
	void checkOrder() throws Exception {
		Cup cup = cup();
		Cup other = cup();
		this.jdbc.update("update \"worldCup\" set status = 'closed', \"closedAt\" = now() where id = ?", cup.id());
		UUID consumerId = consumer();

		assertError(submit(consumerId, cup.id(), json(UUID.randomUUID(), other.winner(), OCCURRED_AT)).andReturn(),
				409, "WORLD_CUP_CLOSED");
		assertError(submit(consumerId, UUID.randomUUID(), json(UUID.randomUUID(), other.winner(), OCCURRED_AT))
			.andReturn(), 404, "WORLD_CUP_NOT_FOUND");
	}

	// ===== 형식 =====

	static List<Arguments> malformedBodies() {
		String id = "\"id\":\"" + UUID.randomUUID() + "\"";
		String winner = "\"winnerProductId\":\"" + UUID.randomUUID() + "\"";
		String at = "\"occurredAt\":\"" + OCCURRED_AT + "\"";
		return List.of(Arguments.of("{}", List.of("id", "winnerProductId", "occurredAt")),
				Arguments.of("[]", List.of("id", "winnerProductId", "occurredAt")),
				Arguments.of("\"text\"", List.of("id", "winnerProductId", "occurredAt")),
				Arguments.of("{" + winner + "," + at + "}", List.of("id")),
				Arguments.of("{\"id\":null," + winner + "," + at + "}", List.of("id")),
				Arguments.of("{\"id\":\"abc\"," + winner + "," + at + "}", List.of("id")),
				Arguments.of("{\"id\":\"1-1-1-1-1\"," + winner + "," + at + "}", List.of("id")),
				Arguments.of("{\"id\":123," + winner + "," + at + "}", List.of("id")),
				Arguments.of("{" + id + "," + at + "}", List.of("winnerProductId")),
				Arguments.of("{" + id + ",\"winnerProductId\":\"abc\"," + at + "}", List.of("winnerProductId")),
				Arguments.of("{" + id + ",\"winnerProductId\":[]," + at + "}", List.of("winnerProductId")),
				Arguments.of("{" + id + "," + winner + "}", List.of("occurredAt")),
				Arguments.of("{" + id + "," + winner + ",\"occurredAt\":null}", List.of("occurredAt")),
				Arguments.of("{" + id + "," + winner + ",\"occurredAt\":\"\"}", List.of("occurredAt")),
				Arguments.of("{" + id + "," + winner + ",\"occurredAt\":\"yesterday\"}", List.of("occurredAt")),
				Arguments.of("{" + id + "," + winner + ",\"occurredAt\":\"2026-11-12\"}", List.of("occurredAt")),
				// 시간대가 없으면 어느 시각인지 정할 수 없다.
				Arguments.of("{" + id + "," + winner + ",\"occurredAt\":\"2026-11-12T05:58:10\"}",
						List.of("occurredAt")),
				Arguments.of("{" + id + "," + winner + ",\"occurredAt\":1731390000}", List.of("occurredAt")),
				// timestamptz에 넣을 수 없는 연도는 500이 되지 않게 거부한다.
				Arguments.of("{" + id + "," + winner + ",\"occurredAt\":\"+10000-01-01T00:00:00Z\"}",
						List.of("occurredAt")),
				Arguments.of("{" + id + "," + winner + ",\"occurredAt\":\"0000-12-31T00:00:00Z\"}",
						List.of("occurredAt")),
				Arguments.of("{\"id\":\"x\",\"winnerProductId\":\"y\",\"occurredAt\":\"z\"}",
						List.of("id", "winnerProductId", "occurredAt")));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("malformedBodies")
	@DisplayName("ROC-289: 형식이 틀린 본문은 400 INVALID_INPUT이고 틀린 항목을 모두 details.fields에 알리며 저장하지 않는다")
	void malformedBody(String body, List<String> expectedFields) throws Exception {
		Cup cup = cup();
		int before = totalResultCount();

		MvcResult result = submit(consumer(), cup.id(), body).andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactlyInAnyOrderElementsOf(expectedFields);
		assertThat(totalResultCount()).isEqualTo(before);
	}

	@Test
	@DisplayName("ROC-289: 본문이 없으면 id·winnerProductId·occurredAt이 모두 빠진 것으로 400 INVALID_INPUT")
	void missingBody() throws Exception {
		Cup cup = cup();

		MvcResult result = this.mvc
			.perform(as(post(WORLD_CUPS + "/" + cup.id() + "/results"), consumer(), AccountRole.CONSUMER))
			.andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactlyInAnyOrder("id", "winnerProductId", "occurredAt");
	}

	@Test
	@DisplayName("ROC-289: JSON이 아닌 본문은 공통 400 INVALID_INPUT이다(details.fields 없음)")
	void brokenJson() throws Exception {
		Cup cup = cup();

		MvcResult result = submit(consumer(), cup.id(), "{not json").andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat((Map<String, Object>) JsonPath.read(body(result), "$.error.details")).isEmpty();
	}

	@Test
	@DisplayName("ROC-289: 형식이 틀린 월드컵 ID는 400 INVALID_INPUT(fields worldCupId)이고, 본문 오류와 함께 모아 알린다")
	void malformedWorldCupId() throws Exception {
		Cup cup = cup();
		UUID consumerId = consumer();

		MvcResult onlyPath = submitTo(consumerId, "not-a-uuid", json(UUID.randomUUID(), cup.winner(), OCCURRED_AT))
			.andReturn();
		MvcResult both = submitTo(consumerId, "1-1-1-1-1", "{}").andReturn();

		assertError(onlyPath, 400, "INVALID_INPUT");
		assertThat(fieldNames(onlyPath)).containsExactly("worldCupId");
		assertError(both, 400, "INVALID_INPUT");
		assertThat(fieldNames(both)).containsExactlyInAnyOrder("worldCupId", "id", "winnerProductId", "occurredAt");
	}

	@Test
	@DisplayName("ROC-289: 형식 오류 400은 없는 월드컵 404·닫힌 월드컵 409보다 먼저다")
	void formatErrorComesFirst() throws Exception {
		Cup closed = cup();
		this.jdbc.update("update \"worldCup\" set status = 'closed', \"closedAt\" = now() where id = ?", closed.id());
		UUID consumerId = consumer();

		MvcResult unknown = submit(consumerId, UUID.randomUUID(), "{}").andReturn();
		MvcResult closedCup = submit(consumerId, closed.id(), "{}").andReturn();

		assertError(unknown, 400, "INVALID_INPUT");
		assertError(closedCup, 400, "INVALID_INPUT");
	}

	// ===== 행동 이벤트와 분리(BR-012) =====

	@Test
	@DisplayName("ROC-289: 우승 결과는 behaviorEvent에 행을 더하지 않고, POST /events는 월드컵 이벤트 종류를 받지 않는다(4종 그대로)")
	void doesNotTouchBehaviorEvents() throws Exception {
		Cup cup = cup();
		UUID consumerId = consumer();
		int before = this.jdbc.queryForObject("select count(*) from \"behaviorEvent\"", Integer.class);

		submit(consumerId, cup.id(), json(UUID.randomUUID(), cup.winner(), OCCURRED_AT));
		submit(consumerId, cup.id(), json(UUID.randomUUID(), cup.candidates().get(2), OCCURRED_AT));

		assertThat(this.jdbc.queryForObject("select count(*) from \"behaviorEvent\"", Integer.class)).isEqualTo(before);
		assertThat(BehaviorEventType.values()).extracting(BehaviorEventType::code)
			.containsExactly("impression", "product_view", "cart_add", "virtual_purchase");
		String event = "{\"events\":[{\"id\":\"" + UUID.randomUUID() + "\",\"eventType\":\"world_cup_winner\","
				+ "\"productId\":\"" + cup.winner() + "\",\"presentedPrice\":3000,\"occurredAt\":\"" + OCCURRED_AT
				+ "\"}]}";
		MvcResult result = this.mvc
			.perform(as(post("/api/v1/events").contentType(MediaType.APPLICATION_JSON).content(event), consumerId,
					AccountRole.CONSUMER))
			.andReturn();
		assertError(result, 400, "INVALID_EVENT");
		assertThat(this.jdbc.queryForObject("select count(*) from \"behaviorEvent\"", Integer.class)).isEqualTo(before);
	}

	// ===== 도우미 =====

	private ResultActions submit(UUID consumerId, UUID worldCupId, String body) throws Exception {
		return submitTo(consumerId, worldCupId.toString(), body);
	}

	private ResultActions submitTo(UUID consumerId, String worldCupId, String body) throws Exception {
		MockHttpServletRequestBuilder request = post(WORLD_CUPS + "/" + worldCupId + "/results")
			.contentType(MediaType.APPLICATION_JSON)
			.content(body);
		return this.mvc.perform(as(request, consumerId, AccountRole.CONSUMER));
	}

	private static Map<String, Object> request(Object id, Object winnerProductId, String occurredAt) {
		Map<String, Object> request = new LinkedHashMap<>();
		request.put("id", id.toString());
		request.put("winnerProductId", winnerProductId.toString());
		request.put("occurredAt", occurredAt);
		return request;
	}

	private static String json(Object id, Object winnerProductId, String occurredAt) {
		return JSON.writeValueAsString(request(id, winnerProductId, occurredAt));
	}

	private Map<String, Object> row(UUID resultId) {
		return this.jdbc.queryForMap("select * from \"worldCupResult\" where id = ?", resultId);
	}

	private String worldCupStatus(UUID worldCupId) {
		return this.jdbc.queryForObject("select status from \"worldCup\" where id = ?", String.class, worldCupId);
	}

	private Instant closedAt(UUID worldCupId) {
		return this.jdbc.queryForObject("select \"closedAt\" from \"worldCup\" where id = ?", OffsetDateTime.class,
				worldCupId)
			.toInstant();
	}

	private static void awaitQuietly(CountDownLatch latch) {
		try {
			latch.await(30, TimeUnit.SECONDS);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	private Instant instant(UUID resultId, String column) {
		String sql = "select \"" + column + "\" from \"worldCupResult\" where id = ?";
		return this.jdbc.queryForObject(sql, OffsetDateTime.class, resultId).toInstant();
	}

	private int resultCount(UUID resultId) {
		return this.jdbc.queryForObject("select count(*) from \"worldCupResult\" where id = ?", Integer.class,
				resultId);
	}

	private int totalResultCount() {
		return this.jdbc.queryForObject("select count(*) from \"worldCupResult\"", Integer.class);
	}

	/** 후보 8개를 가진 진행 중 월드컵. 첫 후보가 우승 상품으로 쓰기 좋은 {@link Cup#winner()}다. */
	private Cup cup() {
		Company company = company();
		UUID cupId = worldCup(company, "결과 월드컵", 0);
		return new Cup(cupId, addEightCandidates(company, cupId));
	}

	private record Cup(UUID id, List<UUID> candidates) {

		UUID winner() {
			return this.candidates.get(0);
		}

	}

}
