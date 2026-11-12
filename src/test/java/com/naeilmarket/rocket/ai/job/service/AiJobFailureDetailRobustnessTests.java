package com.naeilmarket.rocket.ai.job.service;

import java.time.Duration;
import java.time.Instant;
import java.util.AbstractMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import com.naeilmarket.rocket.ai.client.AiJob;
import com.naeilmarket.rocket.ai.client.AiJobError;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.client.AiProperties;
import com.naeilmarket.rocket.ai.client.AiServerClient;
import com.naeilmarket.rocket.ai.job.store.AiJobProperties;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;
import com.naeilmarket.rocket.support.MutableClock;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-213: 실패 원인 로그({@code AI_JOB_FAILURE_DETAIL})를 만들다 예외가 나도 작업 갱신은 끝난 상태로 응답하고, ERROR 한 줄(jobId·예외 종류만)을 남긴다.
 * 작업은 이미 {@code FAILED}로 보관돼 같은 로그를 다시 남길 기회가 없기 때문이다(운영자 알림 실패와 같은 처리).
 */
@ExtendWith(OutputCaptureExtension.class)
class AiJobFailureDetailRobustnessTests {

	/** 읽으려는 순간 예외를 던지는 details. 실제 AI 응답에서는 나오지 않는 모양이라 가짜 클라이언트로만 만든다. */
	private static final class ExplodingDetails extends AbstractMap<String, Object> {

		@Override
		public Object get(Object key) {
			throw new IllegalStateException("details broke");
		}

		@Override
		public Set<Entry<String, Object>> entrySet() {
			return Set.of();
		}

	}

	@Test
	@DisplayName("ROC-213: 원인 로그를 만들다 예외가 나도 갱신한 FAILED 작업을 돌려주고 jobId·예외 종류만 ERROR로 남긴다. 알림 줄은 그대로 한 번이다")
	void detailLogFailureDoesNotBreakRefresh(CapturedOutput output) {
		MutableClock clock = new MutableClock();
		clock.fixAt(Instant.parse("2026-11-09T03:00:00Z"));
		AiJobStore store = new AiJobStore(new AiJobProperties(Duration.ofHours(24), 10), clock);
		StoredAiJob job = store.add("job-" + UUID.randomUUID(), InsightFailureMapper.TYPE, UUID.randomUUID(), "k-1",
				AiJobStatus.CREATED).orElseThrow();
		AiServerClient client = new AiServerClient(
				new AiProperties("http://127.0.0.1:1", "", Duration.ofSeconds(1), Duration.ofSeconds(1))) {

			@Override
			public AiJob getJob(String jobId, String requestId, int maxResponseBytes) {
				// 최상위 traceId·attempts가 있어 알림 줄은 details를 읽지 않는다. 원인 로그만 details를 읽다 예외가 난다.
				return new AiJob(jobId, InsightFailureMapper.TYPE, AiJobStatus.FAILED, "run-9", 3, null,
						new AiJobError("AI_UNAVAILABLE", "x", new ExplodingDetails()));
			}

		};
		AiJobService service = new AiJobService(store, client, new LoggingAiJobFailureNotifier(), clock,
				new DefaultListableBeanFactory().getBeanProvider(AiJobProgressHandler.class));

		StoredAiJob refreshed = service.refresh(job, "req_00000000009a");

		assertThat(refreshed.status()).isEqualTo(AiJobStatus.FAILED);
		assertThat(store.find(job.jobId()).orElseThrow().status()).isEqualTo(AiJobStatus.FAILED);
		String all = output.getAll();
		assertThat(all.lines().filter((line) -> line.contains("AI_JOB_FAILED jobId=" + job.jobId())).count())
			.isEqualTo(1);
		assertThat(all.lines().filter((line) -> line.contains("AI_JOB_FAILURE_DETAIL")).count()).isZero();
		String error = all.lines()
			.filter((line) -> line.contains("failed to log the failure detail of the AI job"))
			.findFirst()
			.orElseThrow();
		assertThat(error).contains("ERROR")
			.contains("jobId=" + job.jobId())
			.contains("requestId=req_00000000009a")
			.contains("reason=IllegalStateException")
			.doesNotContain("details broke");
	}

}
