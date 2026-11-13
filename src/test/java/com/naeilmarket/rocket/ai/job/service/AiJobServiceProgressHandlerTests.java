package com.naeilmarket.rocket.ai.job.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import com.naeilmarket.rocket.ai.client.AiJob;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.client.AiProperties;
import com.naeilmarket.rocket.ai.client.AiServerClient;
import com.naeilmarket.rocket.ai.job.store.AiJobProperties;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.support.FakeAiServer;
import com.naeilmarket.rocket.support.MutableClock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ROC-195: 작업 조회 갱신의 종류별 후처리 확장점. 후처리가 예외를 던져도 갱신 결과는 그대로 돌려주고, AI가 작업을 모르면(404) 보관소에서 지운 뒤
 * 후처리에 알린다. 후처리가 없는 종류는 부르지 않는다.
 */
@ExtendWith(OutputCaptureExtension.class)
class AiJobServiceProgressHandlerTests {

	private final MutableClock clock = new MutableClock();

	private final List<String> removed = new CopyOnWriteArrayList<>();

	private FakeAiServer ai;

	private AiJobStore store;

	private AiJobService service;

	@BeforeEach
	void setUp() {
		this.clock.fixAt(Instant.parse("2026-11-04T03:00:00Z"));
		this.ai = FakeAiServer.start();
		this.store = new AiJobStore(new AiJobProperties(Duration.ofHours(24), 10), this.clock);
		DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
		beans.registerSingleton("throwingHandler", new AiJobProgressHandler() {

			@Override
			public String type() {
				return "idea_analysis";
			}

			@Override
			public void afterStore(StoredAiJob updated, AiJob ai, String requestId) {
				throw new IllegalStateException("handler broke");
			}

			@Override
			public void onRemoved(String jobId) {
				AiJobServiceProgressHandlerTests.this.removed.add(jobId);
			}

		});
		this.service = new AiJobService(this.store,
				new AiServerClient(new AiProperties(this.ai.baseUrl(), "", Duration.ofSeconds(3), Duration.ofSeconds(5))),
				(failure) -> {
				}, this.clock, beans.getBeanProvider(AiJobProgressHandler.class));
	}

	@AfterEach
	void tearDown() {
		this.ai.stop();
	}

	@Test
	@DisplayName("ROC-195: 후처리가 예외를 던져도 갱신한 작업을 돌려주고(조회는 200) ERROR 로그만 남긴다")
	void handlerFailureDoesNotBreakRefresh(CapturedOutput output) {
		StoredAiJob job = add("idea_analysis");
		this.ai.respond("GET", "/ai/v1/jobs/" + job.jobId(), 200,
				"{\"jobId\":\"" + job.jobId() + "\",\"type\":\"idea_analysis\",\"status\":\"WAITING\",\"result\":{}}");

		StoredAiJob refreshed = this.service.refresh(job, "req_0123456789ab");

		assertThat(refreshed.status()).isEqualTo(AiJobStatus.WAITING);
		assertThat(output.getAll()).contains("AI job progress handler failed: jobId=" + job.jobId());
	}

	@Test
	@DisplayName("ROC-195: AI가 작업을 모르면(404) 보관소에서 지우고 그 종류의 후처리에 알린다. 다른 종류는 후처리를 부르지 않는다")
	void removalNotifiesHandler() {
		StoredAiJob idea = add("idea_analysis");
		StoredAiJob insight = add("insight");
		for (StoredAiJob job : List.of(idea, insight)) {
			this.ai.respond("GET", "/ai/v1/jobs/" + job.jobId(), 404,
					"{\"error\":{\"code\":\"JOB_NOT_FOUND\",\"message\":\"x\",\"details\":{}}}");
			assertThatThrownBy(() -> this.service.refresh(job, "req_0123456789ab"))
				.isInstanceOfSatisfying(BusinessException.class,
						(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.JOB_NOT_FOUND));
		}

		assertThat(this.removed).containsExactly(idea.jobId());
		assertThat(this.store.find(idea.jobId())).isEmpty();
	}

	@Test
	@DisplayName("ROC-118: 갱신으로 상태가 바뀌면(WAITING 포함) AI_JOB_UPDATED를 한 번 남기고, 그대로면 남기지 않는다. 식별자 모양이 아닌 traceId는 (unrecognized)다")
	void updatedLogOnlyOnChange(CapturedOutput output) {
		StoredAiJob job = add("idea_analysis");
		String path = "/ai/v1/jobs/" + job.jobId();
		this.ai.respond("GET", path, 200, "{\"jobId\":\"" + job.jobId()
				+ "\",\"type\":\"idea_analysis\",\"status\":\"WAITING\",\"traceId\":\"bad trace\\nAI_JOB_FAKE\",\"result\":{}}");

		this.service.refresh(job, "req_00000000000a");
		this.service.refresh(this.store.find(job.jobId()).orElseThrow(), "req_00000000000b");

		String all = output.getAll();
		assertThat(all).contains("AI_JOB_UPDATED jobId=" + job.jobId()
				+ " type=idea_analysis from=CREATED to=WAITING traceId=(unrecognized) requestId=req_00000000000a");
		assertThat(all.lines().filter((line) -> line.contains("AI_JOB_UPDATED jobId=" + job.jobId() + " ")))
			.hasSize(1);
		assertThat(all).doesNotContain("AI_JOB_FAKE");
	}

	private StoredAiJob add(String type) {
		String jobId = "job-" + UUID.randomUUID();
		return this.store.add(jobId, type, UUID.randomUUID(), "k-" + jobId, AiJobStatus.CREATED).orElseThrow();
	}

}
