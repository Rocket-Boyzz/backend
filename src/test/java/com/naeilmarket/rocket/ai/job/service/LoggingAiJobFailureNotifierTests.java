package com.naeilmarket.rocket.ai.job.service;

import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-118: 운영자 알림 {@code AI_JOB_FAILED}의 traceId는 AI가 준 문자열이라, 식별자 모양이 아니면 {@code (unrecognized)}로 남겨 줄바꿈으로 로그
 * 줄을 꾸밀 수 없게 한다({@link AiJobLog}와 같은 검사).
 */
@ExtendWith(OutputCaptureExtension.class)
class LoggingAiJobFailureNotifierTests {

	private static final Instant AT = Instant.parse("2026-11-05T03:00:00Z");

	@Test
	@DisplayName("ROC-118: 줄바꿈이 든 traceId는 (unrecognized)로 남고 가짜 줄이 생기지 않는다")
	void unrecognizedTraceId(CapturedOutput output) {
		new LoggingAiJobFailureNotifier().notifyFailed(new AiJobFailure("job-n1", "run-1\nAI_JOB_FAKE jobId=forged",
				"insight", "AI_UNAVAILABLE", 3, AT, "req_00000000005a"));

		assertThat(output.getAll()).contains("AI_JOB_FAILED jobId=job-n1 traceId=(unrecognized) type=insight")
			.doesNotContain("AI_JOB_FAKE")
			.doesNotContain("forged");
	}

	@Test
	@DisplayName("ROC-118: 식별자 모양의 traceId(UUID 등)와 모르는 traceId(null)는 그대로 남는다")
	void recognizedAndMissingTraceId(CapturedOutput output) {
		LoggingAiJobFailureNotifier notifier = new LoggingAiJobFailureNotifier();
		notifier.notifyFailed(new AiJobFailure("job-n2", "4f1c2b7e-0d1a-4c8e-9a51-2b6f0e7d3c10", "insight", null, null,
				AT, "req_00000000005b"));
		notifier.notifyFailed(new AiJobFailure("job-n3", null, "insight", null, null, AT, "req_00000000005c"));

		assertThat(output.getAll())
			.contains("AI_JOB_FAILED jobId=job-n2 traceId=4f1c2b7e-0d1a-4c8e-9a51-2b6f0e7d3c10 type=insight")
			.contains("AI_JOB_FAILED jobId=job-n3 traceId=null type=insight");
	}

}
