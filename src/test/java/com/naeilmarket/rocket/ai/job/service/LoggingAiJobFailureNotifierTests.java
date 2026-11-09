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

	@Test
	@DisplayName("ROC-213: AI가 준 code가 식별자 모양([A-Za-z0-9_]{1,64})이 아니면 (unrecognized)로 남기고 가짜 줄·원문이 생기지 않는다")
	void unrecognizedCode(CapturedOutput output) {
		LoggingAiJobFailureNotifier notifier = new LoggingAiJobFailureNotifier();
		String[] bad = { "X\nAI_JOB_FAILED jobId=forged", "코드 없음", "A B", "CODE=forged", "A".repeat(65), "" };
		for (int i = 0; i < bad.length; i++) {
			notifier.notifyFailed(new AiJobFailure("job-c" + i, "run-1", "insight", bad[i], 3, AT, "req_00000000006a"));
		}

		String all = output.getAll();
		for (int i = 0; i < bad.length; i++) {
			assertThat(all).contains("AI_JOB_FAILED jobId=job-c" + i + " traceId=run-1 type=insight code=(unrecognized) attempts=3");
		}
		assertThat(all).doesNotContain("jobId=forged").doesNotContain("코드 없음").doesNotContain("CODE=forged");
		assertThat(all.lines().filter((line) -> line.contains("AI_JOB_FAILED")).count()).isEqualTo(bad.length);
	}

	@Test
	@DisplayName("ROC-213: 식별자 모양의 AI code(64자 포함)는 그대로 남고 null code는 지금처럼 null이다. 줄의 키 순서·이름은 그대로다")
	void recognizedAndNullCodeKeepFormat(CapturedOutput output) {
		LoggingAiJobFailureNotifier notifier = new LoggingAiJobFailureNotifier();
		String longest = "A".repeat(64);
		notifier.notifyFailed(new AiJobFailure("job-k1", "run-1", "idea_analysis", "INSIGHT_VALIDATION_FAILED", 3, AT,
				"req_00000000006b"));
		notifier.notifyFailed(new AiJobFailure("job-k2", "run-1", "intro_draft", longest, null, AT, "req_00000000006c"));
		notifier.notifyFailed(new AiJobFailure("job-k3", "run-1", "insight", null, null, AT, "req_00000000006d"));

		assertThat(output.getAll())
			.contains("AI_JOB_FAILED jobId=job-k1 traceId=run-1 type=idea_analysis code=INSIGHT_VALIDATION_FAILED attempts=3 occurredAt=" + AT + " requestId=req_00000000006b")
			.contains("AI_JOB_FAILED jobId=job-k2 traceId=run-1 type=intro_draft code=" + longest + " attempts=null")
			.contains("AI_JOB_FAILED jobId=job-k3 traceId=run-1 type=insight code=null attempts=null");
	}

}
