package com.naeilmarket.rocket.aijob.service;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import com.naeilmarket.rocket.ai.client.AiJobAccepted;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.client.AiProperties;
import com.naeilmarket.rocket.ai.client.AiServerClient;
import com.naeilmarket.rocket.aijob.config.AiJobProperties;
import com.naeilmarket.rocket.aijob.persistence.AiJobEntry;
import com.naeilmarket.rocket.aijob.persistence.AiJobStore;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.support.MutableClock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ROC-196: {@link AiJobService#create}가 AI 접수가 실패해도 저장소 예약을 돌려주는지(상한 1개로 확인), 접수 응답부터 FAILED인 작업은
 * 그 자리에서 운영자 알림 WARN을 한 번 남기는지 확인한다. AI 서버는 부르지 않고 접수 호출을 직접 넘긴다.
 */
@ExtendWith(OutputCaptureExtension.class)
class AiJobServiceTests {

	private final MutableClock clock = new MutableClock();

	private AiJobService service;

	private AiJobStore store;

	@BeforeEach
	void setUp() {
		this.clock.fixAt(Instant.parse("2026-11-04T01:00:00Z"));
		this.store = new AiJobStore(new AiJobProperties(Duration.ofHours(1), 1), this.clock);
		// create는 넘긴 접수 호출만 쓰므로 주소 없는 클라이언트로 충분하다(호출하면 503).
		AiServerClient client = new AiServerClient(new AiProperties("", "", Duration.ofSeconds(3), Duration.ofSeconds(5)));
		this.service = new AiJobService(this.store, client);
	}

	@Test
	@DisplayName("ROC-196: AI 접수 호출이 예외를 던지면 그대로 전달하고 예약을 돌려줘, 다음 create가 성공한다")
	void releasesReservationWhenSubmitThrows() {
		UUID companyId = UUID.randomUUID();
		IllegalStateException failure = new IllegalStateException("submit failed");

		assertThatThrownBy(() -> this.service.create(companyId, "intro_draft", () -> {
			throw failure;
		})).isSameAs(failure);

		AiJobEntry entry = this.service.create(companyId, "intro_draft", () -> accepted("ai-1", AiJobStatus.CREATED));
		assertThat(this.store.find(entry.jobId())).containsSame(entry);
	}

	@Test
	@DisplayName("ROC-196: AI 접수 응답의 jobId 모양이 틀리면(\"a/b\") 503 AI_UNAVAILABLE과 WARN이고, 예약을 돌려줘 다음 create가 성공한다")
	void rejectsUnusableAiJobIdAndReleasesReservation(CapturedOutput output) {
		UUID companyId = UUID.randomUUID();

		assertThatThrownBy(
				() -> this.service.create(companyId, "intro_draft", () -> accepted("a/b", AiJobStatus.CREATED)))
			.isInstanceOfSatisfying(BusinessException.class, (ex) -> {
				assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.AI_UNAVAILABLE);
				assertThat(ex.getErrorCode().status().value()).isEqualTo(503);
			});
		assertThat(output.getAll()).contains("WARN")
			.contains("AI accepted a job with an unusable jobId: type=intro_draft")
			.doesNotContain("a/b");

		AiJobEntry entry = this.service.create(companyId, "intro_draft", () -> accepted("ai-2", AiJobStatus.CREATED));
		assertThat(this.store.find(entry.jobId())).containsSame(entry);
	}

	@Test
	@DisplayName("ROC-196: AI 접수 응답부터 FAILED면 작업을 만들고 그 자리에서 운영자 알림 WARN을 한 번 남긴다")
	void logsFailedAtAcceptance(CapturedOutput output) {
		UUID companyId = UUID.randomUUID();

		AiJobEntry entry = this.service.create(companyId, "intro_draft", () -> accepted("ai-3", AiJobStatus.FAILED));

		assertThat(entry.status()).isEqualTo(AiJobStatus.FAILED);
		String alert = "AI job failed (operator alert): jobId=" + entry.jobId()
				+ " type=intro_draft traceId=null code=null attempts=null";
		assertThat(output.getAll()).contains(alert).doesNotContain(companyId.toString());
		assertThat(output.getAll().split(Pattern.quote(alert), -1)).hasSize(2);
	}

	private static AiJobAccepted accepted(String aiJobId, AiJobStatus status) {
		return new AiJobAccepted(aiJobId, "intro_draft", status);
	}

}
