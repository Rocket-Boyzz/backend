package com.naeilmarket.rocket.ai.job.store;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.naeilmarket.rocket.ai.client.AiJob;
import com.naeilmarket.rocket.ai.client.AiJobError;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.job.store.AiJobStore.Update;
import com.naeilmarket.rocket.support.MutableClock;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-186: AI 작업 보관소(서버 메모리, 공통 ADR-043 제안). 보관 기간·상한·갱신 규칙을 시계를 멈춘 단위 테스트로 확인한다. API를 거친 확인은
 * {@code AiJobApiTests}·{@code InsightJobCapacityApiTests}가 한다.
 */
class AiJobStoreTests {

	private static final Instant START = Instant.parse("2026-11-08T03:00:00Z");

	private static final Duration TTL = Duration.ofHours(24);

	private static final String TYPE = "insight";

	private final MutableClock clock = new MutableClock();

	private final UUID companyId = UUID.randomUUID();

	private AiJobStore store;

	@BeforeEach
	void setUp() {
		this.clock.fixAt(START);
		this.store = new AiJobStore(new AiJobProperties(TTL, 3), this.clock);
	}

	@Test
	@DisplayName("ROC-186: 보관한 작업은 접수 시각·기업·상태와 함께 찾을 수 있다")
	void addAndFind() {
		StoredAiJob added = this.store.add("job-1", TYPE, this.companyId, "key-1", AiJobStatus.CREATED)
			.orElseThrow();

		StoredAiJob found = this.store.find("job-1").orElseThrow();
		assertThat(found).isEqualTo(added);
		assertThat(found.companyId()).isEqualTo(this.companyId);
		assertThat(found.status()).isEqualTo(AiJobStatus.CREATED);
		assertThat(found.createdAt()).isEqualTo(START);
		assertThat(found.result()).isNull();
		assertThat(found.error()).isNull();
		assertThat(this.store.find("job-2")).isEmpty();
	}

	@Test
	@DisplayName("ROC-186: 이미 있는 jobId는 덮어쓰지 않고 보관하지 않는다(진행 중·끝난 작업 모두, 원래 작업의 기업·상태가 그대로다)")
	void existingJobIdIsNotOverwritten() {
		UUID otherCompany = UUID.randomUUID();
		this.store.add("job-1", TYPE, this.companyId, "key-1", AiJobStatus.RUNNING);

		assertThat(this.store.add("job-1", TYPE, otherCompany, "key-2", AiJobStatus.CREATED)).isEmpty();

		StoredAiJob kept = this.store.find("job-1").orElseThrow();
		assertThat(kept.companyId()).isEqualTo(this.companyId);
		assertThat(kept.status()).isEqualTo(AiJobStatus.RUNNING);
		assertThat(this.store.findActive("key-2")).isEmpty();
		assertThat(this.store.size()).isEqualTo(1);

		this.store.apply("job-1", ai("job-1", AiJobStatus.COMPLETED));
		assertThat(this.store.add("job-1", TYPE, otherCompany, "key-2", AiJobStatus.CREATED)).isEmpty();
		assertThat(this.store.find("job-1").orElseThrow().status()).isEqualTo(AiJobStatus.COMPLETED);
	}

	@Test
	@DisplayName("ROC-186: 접수한 지 보관 기간이 되면 없는 것으로 본다(직전까지는 있다)")
	void expiresAtTtlBoundary() {
		this.store.add("job-1", TYPE, this.companyId, "key-1", AiJobStatus.RUNNING);

		this.clock.fixAt(START.plus(TTL).minusNanos(1));
		assertThat(this.store.find("job-1")).isPresent();
		assertThat(this.store.findActive("key-1")).isPresent();

		this.clock.fixAt(START.plus(TTL));
		assertThat(this.store.find("job-1")).isEmpty();
		assertThat(this.store.findActive("key-1")).isEmpty();
		assertThat(this.store.size()).isZero();
		assertThat(this.store.apply("job-1", ai("job-1", AiJobStatus.COMPLETED))).isEmpty();
	}

	@Test
	@DisplayName("ROC-186: 보관 기간은 상태가 바뀌어도 늘어나지 않는다(접수 시각 기준)")
	void ttlIsMeasuredFromAcceptance() {
		this.store.add("job-1", TYPE, this.companyId, "key-1", AiJobStatus.CREATED);
		this.clock.fixAt(START.plus(Duration.ofHours(23)));
		this.store.apply("job-1", ai("job-1", AiJobStatus.COMPLETED));

		this.clock.fixAt(START.plus(TTL));

		assertThat(this.store.find("job-1")).isEmpty();
	}

	@Test
	@DisplayName("ROC-186: 같은 키의 진행 중 작업만 중복으로 찾고, 끝난 작업·다른 키는 찾지 않는다")
	void findActiveOnlyUnfinishedWithSameKey() {
		this.store.add("job-1", TYPE, this.companyId, "key-1", AiJobStatus.CREATED);
		this.store.add("job-2", TYPE, this.companyId, "key-2", AiJobStatus.RUNNING);

		assertThat(this.store.findActive("key-1")).map(StoredAiJob::jobId).contains("job-1");
		assertThat(this.store.findActive("key-2")).map(StoredAiJob::jobId).contains("job-2");
		assertThat(this.store.findActive("key-3")).isEmpty();

		this.store.apply("job-1", ai("job-1", AiJobStatus.COMPLETED));
		this.store.apply("job-2", ai("job-2", AiJobStatus.FAILED));

		assertThat(this.store.findActive("key-1")).isEmpty();
		assertThat(this.store.findActive("key-2")).isEmpty();
	}

	@Test
	@DisplayName("ROC-186: 상한에 닿으면 가장 오래된 끝난 작업부터 지우고, 진행 중 작업은 지우지 않는다")
	void evictsOldestFinishedFirst() {
		this.store.add("job-1", TYPE, this.companyId, "key-1", AiJobStatus.CREATED);
		this.store.add("job-2", TYPE, this.companyId, "key-2", AiJobStatus.CREATED);
		this.store.add("job-3", TYPE, this.companyId, "key-3", AiJobStatus.CREATED);
		assertThat(this.store.hasRoom()).isFalse();

		// 나중에 접수한 작업이 먼저 끝나도 지우는 순서는 "접수가 가장 오래된 끝난 작업"이다.
		this.store.apply("job-3", ai("job-3", AiJobStatus.FAILED));
		this.store.apply("job-2", ai("job-2", AiJobStatus.COMPLETED));
		assertThat(this.store.hasRoom()).isTrue();

		this.store.add("job-4", TYPE, this.companyId, "key-4", AiJobStatus.CREATED);

		assertThat(this.store.size()).isEqualTo(3);
		assertThat(this.store.find("job-1")).isPresent();
		assertThat(this.store.find("job-2")).isEmpty();
		assertThat(this.store.find("job-3")).isPresent();
		assertThat(this.store.find("job-4")).isPresent();
	}

	@Test
	@DisplayName("ROC-186: 진행 중 작업만으로 꽉 차면 자리가 없다고 알리고, 보관 기간이 지난 작업의 자리는 빈다")
	void noRoomWhenAllUnfinished() {
		this.store.add("job-1", TYPE, this.companyId, "key-1", AiJobStatus.CREATED);
		this.clock.fixAt(START.plusSeconds(10));
		this.store.add("job-2", TYPE, this.companyId, "key-2", AiJobStatus.RUNNING);
		this.store.add("job-3", TYPE, this.companyId, "key-3", AiJobStatus.RUNNING);

		assertThat(this.store.hasRoom()).isFalse();

		this.clock.fixAt(START.plus(TTL));
		assertThat(this.store.hasRoom()).isTrue();
		assertThat(this.store.size()).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-186: 진행 중 작업만 갱신하고 COMPLETED면 result를 보관한다. 끝난 작업은 다시 바뀌지 않는다")
	void appliesOnlyToUnfinishedJobs() {
		this.store.add("job-1", TYPE, this.companyId, "key-1", AiJobStatus.CREATED);

		Update running = this.store
			.apply("job-1", new AiJob("job-1", TYPE, AiJobStatus.RUNNING, "run-1", 1, null, null))
			.orElseThrow();
		assertThat(running.job().status()).isEqualTo(AiJobStatus.RUNNING);
		assertThat(running.job().traceId()).isEqualTo("run-1");
		assertThat(running.job().attempts()).isEqualTo(1);
		assertThat(running.newlyFailed()).isFalse();

		// AI가 나중에 traceId·attempts를 빼도 알던 값을 지우지 않는다.
		JsonNode result = JsonMapper.builder().build().readTree("{\"insight\":{\"summary\":\"요약\"}}");
		Update completed = this.store
			.apply("job-1", new AiJob("job-1", TYPE, AiJobStatus.COMPLETED, null, null, result, null))
			.orElseThrow();
		assertThat(completed.job().status()).isEqualTo(AiJobStatus.COMPLETED);
		assertThat(completed.job().traceId()).isEqualTo("run-1");
		assertThat(completed.job().result()).isEqualTo(result);
		assertThat(completed.newlyFailed()).isFalse();

		Update after = this.store
			.apply("job-1", new AiJob("job-1", TYPE, AiJobStatus.FAILED, "run-2", 3, null,
					new AiJobError("X", "m", Map.of())))
			.orElseThrow();
		assertThat(after.job().status()).isEqualTo(AiJobStatus.COMPLETED);
		assertThat(after.job().error()).isNull();
		assertThat(after.newlyFailed()).isFalse();
	}

	@Test
	@DisplayName("ROC-118: apply 결과에 이 호출이 바꾸기 전 상태·traceId가 담긴다. 끝난 작업은 이전 값과 지금 값이 같다")
	void updateCarriesPreviousValues() {
		this.store.add("job-1", TYPE, this.companyId, "key-1", AiJobStatus.CREATED);

		Update running = this.store
			.apply("job-1", new AiJob("job-1", TYPE, AiJobStatus.RUNNING, "run-1", null, null, null))
			.orElseThrow();
		assertThat(running.previousStatus()).isEqualTo(AiJobStatus.CREATED);
		assertThat(running.previousTraceId()).isNull();

		Update completed = this.store
			.apply("job-1", new AiJob("job-1", TYPE, AiJobStatus.COMPLETED, "run-1", null, null, null))
			.orElseThrow();
		assertThat(completed.previousStatus()).isEqualTo(AiJobStatus.RUNNING);
		assertThat(completed.previousTraceId()).isEqualTo("run-1");

		Update after = this.store
			.apply("job-1", new AiJob("job-1", TYPE, AiJobStatus.FAILED, "run-2", null, null, null))
			.orElseThrow();
		assertThat(after.previousStatus()).isEqualTo(AiJobStatus.COMPLETED).isEqualTo(after.job().status());
		assertThat(after.previousTraceId()).isEqualTo("run-1").isEqualTo(after.job().traceId());
	}

	@Test
	@DisplayName("ROC-186: 진행 중에서 FAILED로 바뀐 호출 한 번만 newlyFailed가 true이고 error를 보관한다")
	void failureIsReportedOnce() {
		this.store.add("job-1", TYPE, this.companyId, "key-1", AiJobStatus.RUNNING);
		AiJobError error = new AiJobError("INSIGHT_VALIDATION_FAILED", "실패", Map.of("attempts", 3));

		Update first = this.store.apply("job-1", new AiJob("job-1", TYPE, AiJobStatus.FAILED, "run-9", null, null, error))
			.orElseThrow();
		Update second = this.store
			.apply("job-1", new AiJob("job-1", TYPE, AiJobStatus.FAILED, "run-9", null, null, error))
			.orElseThrow();

		assertThat(first.newlyFailed()).isTrue();
		assertThat(first.job().error()).isEqualTo(error);
		assertThat(second.newlyFailed()).isFalse();
	}

	@Test
	@DisplayName("ROC-186: 없는 작업은 갱신할 수 없고, 지운 작업은 찾을 수 없다")
	void applyMissingAndRemove() {
		assertThat(this.store.apply("none", ai("none", AiJobStatus.RUNNING))).isEqualTo(Optional.empty());

		this.store.add("job-1", TYPE, this.companyId, "key-1", AiJobStatus.CREATED);
		this.store.remove("job-1");
		this.store.remove("job-1");

		assertThat(this.store.find("job-1")).isEmpty();
		assertThat(this.store.findActive("key-1")).isEmpty();
	}

	@Test
	@DisplayName("ROC-186: 보관한 작업의 문자열 표현에 결과 내용과 기업 ID가 없다")
	void toStringHidesResultAndCompany() {
		this.store.add("job-1", TYPE, this.companyId, "key-1", AiJobStatus.RUNNING);
		JsonNode result = JsonMapper.builder().build().readTree("{\"insight\":\"비밀 분석 내용\"}");
		StoredAiJob done = this.store
			.apply("job-1", new AiJob("job-1", TYPE, AiJobStatus.COMPLETED, null, null, result, null))
			.orElseThrow()
			.job();

		assertThat(done.toString()).doesNotContain("비밀 분석 내용").doesNotContain(this.companyId.toString());
	}

	@Test
	@DisplayName("ROC-195: WAITING(1차 분석이 네이버 결과를 기다림)은 진행 중이라 상한 정리에서 지우지 않고, 갱신할 수 있으며 결과는 보관하지 않는다")
	void waitingIsActive() {
		this.store.add("job-1", "idea_analysis", this.companyId, "key-1", AiJobStatus.CREATED);
		this.store.apply("job-1", new AiJob("job-1", "idea_analysis", AiJobStatus.WAITING, null, null,
				JsonMapper.builder().build().readTree("{\"elements\":[]}"), null));
		this.store.add("job-2", TYPE, this.companyId, "key-2", AiJobStatus.RUNNING);
		this.store.add("job-3", TYPE, this.companyId, "key-3", AiJobStatus.RUNNING);

		StoredAiJob waiting = this.store.find("job-1").orElseThrow();
		assertThat(waiting.status()).isEqualTo(AiJobStatus.WAITING);
		assertThat(waiting.isActive()).isTrue();
		assertThat(waiting.result()).isNull();
		assertThat(this.store.findActive("key-1")).isPresent();
		assertThat(this.store.hasRoom()).isFalse();

		this.store.apply("job-1", ai("job-1", AiJobStatus.RUNNING));
		assertThat(this.store.find("job-1").orElseThrow().status()).isEqualTo(AiJobStatus.RUNNING);
	}

	private static AiJob ai(String jobId, AiJobStatus status) {
		return new AiJob(jobId, TYPE, status, null, null, null, null);
	}

}
