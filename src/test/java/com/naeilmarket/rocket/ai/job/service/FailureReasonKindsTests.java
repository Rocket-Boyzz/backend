package com.naeilmarket.rocket.ai.job.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.naeilmarket.rocket.ai.client.AiJobError;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-213: 실패 원인을 로그에 남길 때 AI의 {@code details.failedAttempts}에서 "사유 종류"만 뽑는 규칙. 사유 문장 뒷부분에는 LLM 응답 조각이 들어갈 수
 * 있으므로, 첫 ':' 앞의 종류 토큰(과 llm의 예외 종류 이름)만 남기고 한글 문장·숫자·줄바꿈은 로그에 나가지 않는다.
 */
class FailureReasonKindsTests {

	/** 결과에 나올 수 있는 글자: 종류·예외 이름 글자와 우리가 붙이는 구분자뿐이다. */
	private static final String ALLOWED = "[A-Za-z0-9_.:+,\\-]*(\\.\\.\\.)?";

	private static AiJobError errorWith(Object failedAttempts) {
		return new AiJobError("INSIGHT_VALIDATION_FAILED", "원문", Map.of("attempts", 3, "failedAttempts", failedAttempts));
	}

	private static Map<String, Object> attempt(int number, Object... reasons) {
		return Map.of("attempt", number, "reasons", Arrays.asList(reasons));
	}

	@Test
	@DisplayName("ROC-213: 시도마다 사유 종류를 '시도번호:종류'로 잇고, llm은 예외 종류 이름을 덧붙인다")
	void extractsKindsPerAttempt() {
		String kinds = FailureReasonKinds.of(errorWith(
				List.of(attempt(1, "schema: risk missing"), attempt(2, "llm: Timeout"), attempt(3, "banned: 최고"))));

		assertThat(kinds).isEqualTo("1:schema,2:llm:Timeout,3:banned");
	}

	@Test
	@DisplayName("ROC-213: 한 시도에 사유가 여럿이면 '+'로 잇는다")
	void multipleReasonsInOneAttempt() {
		String kinds = FailureReasonKinds
			.of(errorWith(List.of(attempt(1, "schema: risk missing", "banned: 최고", "schema: again"))));

		assertThat(kinds).isEqualTo("1:schema+banned+schema");
	}

	@Test
	@DisplayName("ROC-213: llm의 예외 이름은 [A-Za-z0-9_.]+ 모양일 때만 남긴다(점이 든 클래스 이름은 허용)")
	void llmExceptionNameOnlyWhenIdentifier() {
		String kinds = FailureReasonKinds.of(errorWith(List.of(
				attempt(1, "llm: java.net.http.HttpTimeoutException"), attempt(2, "llm: 서버가 응답하지 않습니다"),
				attempt(3, "llm: Timeout: connection reset by peer"))));

		assertThat(kinds).isEqualTo("1:llm:java.net.http.HttpTimeoutException,2:llm,3:llm");
	}

	@Test
	@DisplayName("ROC-213: llm 뒤가 숫자뿐이거나 숫자·기호로 시작하면(429·5xx 상태 같은 값) 예외 이름이 아니므로 남기지 않는다. 영문자로 시작하면 숫자가 섞여도 남긴다")
	void llmNameMustStartWithLetter() {
		String kinds = FailureReasonKinds.of(errorWith(List.of(attempt(1, "llm: 429"), attempt(2, "llm: 5xx"),
				attempt(3, "llm: _Timeout"), attempt(4, "llm: .Timeout"), attempt(5, "llm: Http429Exception"))));

		assertThat(kinds).isEqualTo("1:llm,2:llm,3:llm,4:llm,5:llm:Http429Exception");
	}

	@Test
	@DisplayName("ROC-213: 한글 문장·숫자·줄바꿈·':' 없는 문장은 종류가 될 수 없어 other로 남고 원문은 나가지 않는다")
	void adversarialReasonsNeverLeak() {
		List<Object> reasons = List.of("금지어가 있습니다: 사과", "12345: abc", "schema\nAI_JOB_FORGED jobId=x: y", "문장만 있고 콜론이 없다",
				"just words without colon", ":leading colon", "", "   ", "a b: c", "sch@ema: x");
		for (Object reason : reasons) {
			String kinds = FailureReasonKinds.of(errorWith(List.of(attempt(1, reason))));

			assertThat(kinds).as(String.valueOf(reason)).isEqualTo("1:other");
		}
	}

	@Test
	@DisplayName("ROC-213: 종류 뒤의 문장(한글·숫자·줄바꿈·응답 조각)은 결과에 들어가지 않는다")
	void textAfterKindIsDropped() {
		String kinds = FailureReasonKinds.of(errorWith(List.of(
				attempt(1, "schema: 응답 {\"risk\":\"매우 위험 12345\"}"), attempt(2, "llm: 줄1\n줄2 AI_JOB_FORGED"))));

		assertThat(kinds).isEqualTo("1:schema,2:llm");
	}

	@Test
	@DisplayName("ROC-213: 어떤 입력에도 결과는 종류·구분자 글자뿐이고 200자를 넘지 않는다")
	void outputIsAlwaysTokensAndShort() {
		List<Object> nasty = new ArrayList<>();
		nasty.add("schema: " + "가".repeat(5000));
		nasty.add("x".repeat(5000) + ": y");
		nasty.add("llm: " + "A".repeat(5000));
		nasty.add("a:b:c:d");
		nasty.add(null);
		nasty.add(42);
		nasty.add(Map.of("k", "v"));
		List<Object> attempts = new ArrayList<>();
		for (int i = 1; i <= 50; i++) {
			attempts.add(attempt(i, nasty.toArray()));
		}

		String kinds = FailureReasonKinds.of(errorWith(attempts));

		assertThat(kinds).hasSizeLessThanOrEqualTo(FailureReasonKinds.MAX_LENGTH).matches(ALLOWED);
	}

	@Test
	@DisplayName("ROC-213: 시도 번호는 AI가 준 값이 아니라 목록 순서(1부터)를 쓴다")
	void attemptNumberIsPosition() {
		String kinds = FailureReasonKinds.of(errorWith(List.of(
				Map.of("attempt", "열", "reasons", List.of("schema: a")), Map.of("attempt", 999999, "reasons", List.of("llm: Timeout")))));

		assertThat(kinds).isEqualTo("1:schema,2:llm:Timeout");
	}

	@Test
	@DisplayName("ROC-213: failedAttempts가 없거나 모양이 다르면 none이다(예외를 던지지 않는다)")
	void absentOrMalformedIsNone() {
		assertThat(FailureReasonKinds.of(null)).isEqualTo(FailureReasonKinds.NONE);
		assertThat(FailureReasonKinds.of(new AiJobError("NO_DATA", "x", Map.of()))).isEqualTo("none");
		assertThat(FailureReasonKinds.of(new AiJobError("NO_DATA", "x", null))).isEqualTo("none");
		assertThat(FailureReasonKinds.of(errorWith("not a list"))).isEqualTo("none");
		assertThat(FailureReasonKinds.of(errorWith(List.of()))).isEqualTo("none");
		assertThat(FailureReasonKinds.of(errorWith(List.of("text", 1, Map.of("attempt", 1))))).isEqualTo("none");
		assertThat(FailureReasonKinds.of(errorWith(List.of(Map.of("attempt", 1, "reasons", "schema: x")))))
			.isEqualTo("none");
		assertThat(FailureReasonKinds.of(errorWith(List.of(Map.of("attempt", 1, "reasons", List.of()))))).isEqualTo("none");
	}

}
