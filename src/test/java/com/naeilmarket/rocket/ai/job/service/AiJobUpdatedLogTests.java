package com.naeilmarket.rocket.ai.job.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.client.AiProperties;
import com.naeilmarket.rocket.ai.client.AiServerClient;
import com.naeilmarket.rocket.ai.job.store.AiJobProperties;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;
import com.naeilmarket.rocket.support.FakeAiServer;
import com.naeilmarket.rocket.support.MutableClock;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-118: {@link AiJobService#refresh}의 {@code AI_JOB_UPDATED} 로그. 바뀐 것을 처음 반영한 호출만 남기고, FAILED면 traceId를 오류 details에서도
 * 찾으며(운영자 알림과 같은 값), {@code AI_JOB_FAILED}보다 먼저 남긴다. 실제 알림 구현({@link LoggingAiJobFailureNotifier})을 쓴다.
 */
@ExtendWith(OutputCaptureExtension.class)
class AiJobUpdatedLogTests {

	private static final String TYPE = "insight";

	private final MutableClock clock = new MutableClock();

	private FakeAiServer ai;

	private AiJobStore store;

	private AiJobService service;

	@BeforeEach
	void setUp() {
		this.clock.fixAt(Instant.parse("2026-11-05T03:00:00Z"));
		this.ai = FakeAiServer.start();
		this.store = new AiJobStore(new AiJobProperties(Duration.ofHours(24), 10), this.clock);
		this.service = new AiJobService(this.store,
				new AiServerClient(new AiProperties(this.ai.baseUrl(), "", Duration.ofSeconds(3), Duration.ofSeconds(5))),
				new LoggingAiJobFailureNotifier(), this.clock,
				new DefaultListableBeanFactory().getBeanProvider(AiJobProgressHandler.class));
	}

	@AfterEach
	void tearDown() {
		this.ai.stop();
	}

	@Test
	@DisplayName("ROC-118: 같은 진행 중 작업에 같은 전이(CREATED→RUNNING)가 두 번 와도(이전 사본으로 연속 갱신) AI_JOB_UPDATED는 한 번이다")
	void sameTransitionTwiceLogsOnce(CapturedOutput output) {
		StoredAiJob job = add();
		aiJobIs(job, "{\"status\":\"RUNNING\",\"traceId\":\"run-1\"}");

		// 두 조회가 같은 CREATED 사본을 읽고 차례로 갱신한 경우(동시 조회와 같다).
		this.service.refresh(job, "req_00000000001a");
		this.service.refresh(job, "req_00000000001b");

		List<String> updated = lines(output, "AI_JOB_UPDATED jobId=" + job.jobId() + " ");
		assertThat(updated).singleElement()
			.asString()
			.contains("from=CREATED to=RUNNING traceId=run-1 requestId=req_00000000001a");
	}

	@Test
	@DisplayName("ROC-118: 상태는 그대로이고 traceId만 바뀌면 AI_JOB_UPDATED(from=to)를 남긴다")
	void traceIdChangeAloneIsLogged(CapturedOutput output) {
		StoredAiJob job = add();
		aiJobIs(job, "{\"status\":\"RUNNING\",\"traceId\":\"run-1\"}");
		this.service.refresh(job, "req_00000000002a");
		aiJobIs(job, "{\"status\":\"RUNNING\",\"traceId\":\"run-2\"}");
		this.service.refresh(this.store.find(job.jobId()).orElseThrow(), "req_00000000002b");
		this.service.refresh(this.store.find(job.jobId()).orElseThrow(), "req_00000000002c");

		List<String> updated = lines(output, "AI_JOB_UPDATED jobId=" + job.jobId() + " ");
		assertThat(updated).hasSize(2);
		assertThat(updated.get(1)).contains("from=RUNNING to=RUNNING traceId=run-2 requestId=req_00000000002b");
	}

	@Test
	@DisplayName("ROC-118: FAILED로 바뀌면 AI_JOB_UPDATED to=FAILED가 AI_JOB_FAILED보다 먼저 남고, traceId가 오류 details에만 있으면 두 줄 모두 그 값을 쓴다")
	void failedUsesDetailsTraceIdAndComesFirst(CapturedOutput output) {
		StoredAiJob job = add();
		aiJobIs(job, "{\"status\":\"FAILED\",\"error\":{\"code\":\"AI_UNAVAILABLE\",\"message\":\"실패 원문\","
				+ "\"details\":{\"traceId\":\"run-d\",\"attempts\":3}}}");

		this.service.refresh(job, "req_00000000003a");

		List<String> all = output.getAll().lines().toList();
		int updatedAt = indexOf(all, "AI_JOB_UPDATED jobId=" + job.jobId() + " ");
		int failedAt = indexOf(all, "AI_JOB_FAILED jobId=" + job.jobId() + " ");
		assertThat(updatedAt).isNotNegative().isLessThan(failedAt);
		assertThat(all.get(updatedAt))
			.contains("from=CREATED to=FAILED traceId=run-d requestId=req_00000000003a");
		assertThat(all.get(failedAt)).contains("traceId=run-d");
		assertThat(output.getAll()).doesNotContain("실패 원문");
	}

	@Test
	@DisplayName("ROC-118: 끝난 작업을 다시 갱신해도(details에만 traceId가 있는 FAILED) AI_JOB_UPDATED를 다시 남기지 않는다")
	void finishedJobIsNotLoggedAgain(CapturedOutput output) {
		StoredAiJob job = add();
		aiJobIs(job, "{\"status\":\"FAILED\",\"error\":{\"code\":\"AI_UNAVAILABLE\",\"message\":\"x\","
				+ "\"details\":{\"traceId\":\"run-d\"}}}");
		this.service.refresh(job, "req_00000000004a");

		// 이전 사본(CREATED)으로 한 번 더 갱신해도 보관소는 이미 끝난 작업이라 바뀌지 않는다.
		this.service.refresh(job, "req_00000000004b");

		assertThat(lines(output, "AI_JOB_UPDATED jobId=" + job.jobId() + " ")).hasSize(1);
		assertThat(lines(output, "AI_JOB_FAILED jobId=" + job.jobId() + " ")).hasSize(1);
	}

	private StoredAiJob add() {
		String jobId = "job-" + UUID.randomUUID();
		return this.store.add(jobId, TYPE, UUID.randomUUID(), "k-" + jobId, AiJobStatus.CREATED).orElseThrow();
	}

	/** AI 작업 조회 응답. {@code fields}는 jobId·type 뒤에 붙일 JSON 객체({@code {...}})다. */
	private void aiJobIs(StoredAiJob job, String fields) {
		this.ai.respond("GET", "/ai/v1/jobs/" + job.jobId(), 200,
				"{\"jobId\":\"" + job.jobId() + "\",\"type\":\"" + TYPE + "\"," + fields.substring(1));
	}

	private static List<String> lines(CapturedOutput output, String needle) {
		return output.getAll().lines().filter((line) -> line.contains(needle)).toList();
	}

	private static int indexOf(List<String> lines, String needle) {
		for (int i = 0; i < lines.size(); i++) {
			if (lines.get(i).contains(needle)) {
				return i;
			}
		}
		return -1;
	}

}
