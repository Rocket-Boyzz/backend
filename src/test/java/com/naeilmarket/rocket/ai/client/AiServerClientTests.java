package com.naeilmarket.rocket.ai.client;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.net.ssl.SSLException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.ResourceAccessException;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.error.ForwardedErrorException;
import com.naeilmarket.rocket.support.FakeAiServer;
import com.naeilmarket.rocket.support.FakeAiServer.RecordedRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ROC-185: AI 서버 호출 클라이언트. 로컬 가짜 AI 서버(실제 소켓)로 요청 모양, 응답 파싱, 오류 변환, 시간 상한,
 * 재시도 없음, 토큰 비노출을 확인한다. 근거: AI 서버 API 명세서 §3, 공통 ADR-001·011·013·014·019.
 */
@ExtendWith(OutputCaptureExtension.class)
class AiServerClientTests {

	private static final String TOKEN = "service-token-value-1234";

	private static final String REQUEST_ID = "req_0123456789ab";

	private static final String INSIGHTS = "/ai/v1/insights";

	private static final String JOB_ID = "6f1c2b6e-6c9d-4a43-9d0e-0a8f5e2f7a11";

	private static final String JOB_PATH = "/ai/v1/jobs/" + JOB_ID;

	private static final Duration SHORT_READ_TIMEOUT = Duration.ofMillis(400);

	private FakeAiServer ai;

	@BeforeEach
	void startServer() {
		this.ai = FakeAiServer.start();
	}

	@AfterEach
	void stopServer() {
		this.ai.stop();
	}

	// ---- 접수 ----

	@Test
	@DisplayName("ROC-185: 접수 202 응답의 jobId·type·status를 읽고 모르는 필드는 무시한다")
	void submitParsesAcceptedResponse() {
		this.ai.respond("POST", INSIGHTS, 202,
				"{\"jobId\":\"" + JOB_ID + "\",\"type\":\"insight\",\"status\":\"CREATED\",\"statusUrl\":\"/ai/v1/jobs/"
						+ JOB_ID + "\",\"extra\":{\"a\":1}}");

		AiJobAccepted accepted = client(TOKEN).submit("/insights", insightBody(), REQUEST_ID);

		assertThat(accepted.jobId()).isEqualTo(JOB_ID);
		assertThat(accepted.type()).isEqualTo("insight");
		assertThat(accepted.status()).isEqualTo(AiJobStatus.CREATED);
	}

	@Test
	@DisplayName("ROC-185: 접수 요청은 POST /ai/v1{path}로 가고, 본문은 camelCase JSON(날짜는 ISO 문자열)이다")
	void submitSendsJsonBodyToVersionedPath() {
		stubAccepted();

		client(TOKEN).submit("/insights", insightBody(), REQUEST_ID);

		RecordedRequest request = onlyRequest();
		assertThat(request.method()).isEqualTo("POST");
		assertThat(request.path()).isEqualTo(INSIGHTS);
		assertThat(request.header("Content-Type")).startsWith("application/json");
		assertThat(request.body()).contains("\"productId\":\"p-1\"")
			.contains("\"from\":\"2026-11-01\"")
			.contains("\"to\":\"2026-11-07\"")
			.contains("\"unit\":\"day\"");
	}

	@Test
	@DisplayName("ROC-185: 접수 응답에 jobId가 없거나 상태 값을 모르면 형식 이상이라 503 AI_UNAVAILABLE이다")
	void submitRejectsMalformedAcceptedResponse() {
		this.ai.respond("POST", INSIGHTS, 202, "{\"type\":\"insight\",\"status\":\"CREATED\"}");
		expectUnavailable(() -> client(TOKEN).submit("/insights", insightBody(), REQUEST_ID));

		this.ai.respond("POST", INSIGHTS, 202, "{\"jobId\":\"" + JOB_ID + "\",\"type\":\"insight\",\"status\":\"DONE\"}");
		expectUnavailable(() -> client(TOKEN).submit("/insights", insightBody(), REQUEST_ID));
	}

	@Test
	@DisplayName("ROC-185: 경로는 /로 시작해야 하고 ?·#·..가 있으면 호출 전에 IllegalArgumentException이다")
	void submitRejectsUnsafePath() {
		AiServerClient client = client(TOKEN);
		for (String unsafe : List.of("insights", "", "/insights?x=1", "/insights#x", "/a/../b", "/..", "/a/..")) {
			assertThatThrownBy(() -> client.submit(unsafe, insightBody(), REQUEST_ID))
				.isInstanceOf(IllegalArgumentException.class);
		}
		assertThat(this.ai.requests()).isEmpty();
	}

	// ---- 작업 조회 ----

	@Test
	@DisplayName("ROC-185: COMPLETED 작업은 result를 원본 JSON 노드 그대로 돌려준다")
	void getJobParsesCompleted() {
		this.ai.respond("GET", JOB_PATH, 200, "{\"jobId\":\"" + JOB_ID + "\",\"type\":\"insight\","
				+ "\"status\":\"COMPLETED\",\"traceId\":\"run-q8w2e5r1t9\","
				+ "\"result\":{\"summary\":\"조회는 늘었지만 구매는 그대로입니다\",\"items\":[1,2,{\"k\":null}],\"ratio\":0.125}}");

		AiJob job = client(TOKEN).getJob(JOB_ID, REQUEST_ID);

		assertThat(job.jobId()).isEqualTo(JOB_ID);
		assertThat(job.type()).isEqualTo("insight");
		assertThat(job.status()).isEqualTo(AiJobStatus.COMPLETED);
		assertThat(job.traceId()).isEqualTo("run-q8w2e5r1t9");
		assertThat(job.attempts()).isNull();
		assertThat(job.error()).isNull();
		assertThat(job.result().get("summary").asString()).isEqualTo("조회는 늘었지만 구매는 그대로입니다");
		assertThat(job.result().get("items")).hasSize(3);
		assertThat(job.result().get("ratio").doubleValue()).isEqualTo(0.125);
	}

	@Test
	@DisplayName("ROC-185: FAILED 작업은 error의 code·message·details를 담는다")
	void getJobParsesFailed() {
		this.ai.respond("GET", JOB_PATH, 200,
				"{\"jobId\":\"" + JOB_ID + "\",\"type\":\"insight\",\"status\":\"FAILED\",\"traceId\":\"run-1\","
						+ "\"error\":{\"code\":\"INSIGHT_VALIDATION_FAILED\",\"message\":\"검증에 3번 실패했습니다.\","
						+ "\"details\":{\"attempts\":3,\"traceId\":\"run-1\"}}}");

		AiJob job = client(TOKEN).getJob(JOB_ID, REQUEST_ID);

		assertThat(job.status()).isEqualTo(AiJobStatus.FAILED);
		assertThat(job.result()).isNull();
		assertThat(job.error().code()).isEqualTo("INSIGHT_VALIDATION_FAILED");
		assertThat(job.error().message()).isEqualTo("검증에 3번 실패했습니다.");
		assertThat(job.error().details()).containsEntry("attempts", 3).containsEntry("traceId", "run-1");
	}

	@Test
	@DisplayName("ROC-185: RUNNING 작업은 result 없이 attempts를 담을 수 있다")
	void getJobParsesRunningWithAttempts() {
		this.ai.respond("GET", JOB_PATH, 200,
				"{\"jobId\":\"" + JOB_ID + "\",\"type\":\"insight\",\"status\":\"RUNNING\",\"attempts\":2}");

		AiJob job = client(TOKEN).getJob(JOB_ID, REQUEST_ID);

		assertThat(job.status()).isEqualTo(AiJobStatus.RUNNING);
		assertThat(job.attempts()).isEqualTo(2);
		assertThat(job.traceId()).isNull();
		assertThat(job.result()).isNull();
		assertThat(job.error()).isNull();
	}

	@Test
	@DisplayName("ROC-185: result가 JSON null이면 없는 것으로 본다")
	void getJobTreatsJsonNullResultAsAbsent() {
		this.ai.respond("GET", JOB_PATH, 200,
				"{\"jobId\":\"" + JOB_ID + "\",\"type\":\"insight\",\"status\":\"COMPLETED\",\"result\":null}");

		assertThat(client(TOKEN).getJob(JOB_ID, REQUEST_ID).result()).isNull();
	}

	@Test
	@DisplayName("ROC-185: 작업 조회는 GET /ai/v1/jobs/{jobId}로 간다")
	void getJobRequestsJobPath() {
		this.ai.respond("GET", JOB_PATH, 200,
				"{\"jobId\":\"" + JOB_ID + "\",\"type\":\"insight\",\"status\":\"RUNNING\"}");

		client(TOKEN).getJob(JOB_ID, REQUEST_ID);

		assertThat(onlyRequest().method()).isEqualTo("GET");
		assertThat(onlyRequest().path()).isEqualTo(JOB_PATH);
	}

	@Test
	@DisplayName("ROC-185: jobId는 [A-Za-z0-9_-]{1,64}만 허용하고, 경로를 바꿀 수 있는 값은 호출 전에 IllegalArgumentException이다")
	void getJobRejectsUnsafeJobId() {
		AiServerClient client = client(TOKEN);
		for (String unsafe : List.of("../insights", "a/b", "a?b=1", "a#b", "a b", "a%2Fb", "한글", "x".repeat(65))) {
			assertThatThrownBy(() -> client.getJob(unsafe, REQUEST_ID)).isInstanceOf(IllegalArgumentException.class);
		}
		assertThat(this.ai.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-185: 응답의 jobId가 요청한 jobId와 다르면 형식 이상이라 503 AI_UNAVAILABLE이고 WARN을 남긴다")
	void getJobRejectsMismatchedJobId(CapturedOutput output) {
		this.ai.respond("GET", JOB_PATH, 200,
				"{\"jobId\":\"other-job\",\"type\":\"insight\",\"status\":\"COMPLETED\",\"result\":{}}");

		expectUnavailable(() -> client(TOKEN).getJob(JOB_ID, REQUEST_ID));

		assertThat(output.getAll()).contains("WARN").contains("AI response not recognized").contains(REQUEST_ID);
	}

	@Test
	@DisplayName("ROC-185: jobId가 비어 있으면 호출하지 않고 IllegalArgumentException이다")
	void getJobRequiresJobId() {
		assertThatThrownBy(() -> client(TOKEN).getJob(" ", REQUEST_ID)).isInstanceOf(IllegalArgumentException.class);
		assertThat(this.ai.requests()).isEmpty();
	}

	// ---- 헤더 ----

	@Test
	@DisplayName("ROC-185: 모든 요청에 X-Request-Id·Accept, 토큰이 있으면 Authorization Bearer가 실린다")
	void sendsRequestIdAcceptAndBearerToken() {
		stubAccepted();
		this.ai.respond("GET", JOB_PATH, 200,
				"{\"jobId\":\"" + JOB_ID + "\",\"type\":\"insight\",\"status\":\"RUNNING\"}");
		AiServerClient client = client(TOKEN);

		client.submit("/insights", insightBody(), REQUEST_ID);
		client.getJob(JOB_ID, REQUEST_ID);

		assertThat(this.ai.requests()).hasSize(2).allSatisfy((request) -> {
			assertThat(request.header("X-Request-Id")).isEqualTo(REQUEST_ID);
			assertThat(request.header("Authorization")).isEqualTo("Bearer " + TOKEN);
			assertThat(request.header("Accept")).contains("application/json");
		});
	}

	@Test
	@DisplayName("ROC-185: 토큰이 비어 있으면 Authorization 헤더를 보내지 않는다")
	void omitsAuthorizationWhenTokenBlank() {
		stubAccepted();
		this.ai.respond("GET", JOB_PATH, 200,
				"{\"jobId\":\"" + JOB_ID + "\",\"type\":\"insight\",\"status\":\"RUNNING\"}");
		AiServerClient client = client("");

		client.submit("/insights", insightBody(), REQUEST_ID);
		client.getJob(JOB_ID, REQUEST_ID);

		assertThat(this.ai.requests()).hasSize(2).allSatisfy((request) -> {
			assertThat(request.headers()).doesNotContainKey("authorization");
			assertThat(request.header("X-Request-Id")).isEqualTo(REQUEST_ID);
		});
	}

	@Test
	@DisplayName("ROC-185: requestId가 null·빈 값·헤더로 쓸 수 없는 값이면 RequestIdFilter와 같은 형식으로 새로 만들고 로그를 남긴다")
	void generatesRequestIdWhenMissing(CapturedOutput output) {
		stubAccepted();
		AiServerClient client = client(TOKEN);

		client.submit("/insights", insightBody(), null);
		client.submit("/insights", insightBody(), "  ");
		client.submit("/insights", insightBody(), "bad\r\nX-Injected: 1");

		assertThat(this.ai.requests()).hasSize(3).allSatisfy((request) -> assertThat(request.header("X-Request-Id"))
			.matches("req_[0-9a-f]{12}"));
		assertThat(this.ai.requests().get(2).headers()).doesNotContainKey("x-injected");
		assertThat(output.getAll()).contains("requestId").contains("generated");
	}

	// ---- AI 오류 전달 ----

	@Test
	@DisplayName("ROC-185: AI의 400 공통 오류는 상태·code·message·details를 그대로 담은 예외가 된다")
	void relaysClientErrors() {
		this.ai.respond("POST", INSIGHTS, 400,
				"{\"error\":{\"code\":\"INVALID_RANGE\",\"message\":\"조회 시작일이 종료일보다 늦습니다.\","
						+ "\"requestId\":\"req_ai\",\"details\":{\"fields\":[{\"field\":\"from\",\"reason\":\"after to\"}]}}}");

		assertThatThrownBy(() -> client(TOKEN).submit("/insights", insightBody(), REQUEST_ID))
			.isInstanceOfSatisfying(ForwardedErrorException.class, (ex) -> {
				assertThat(ex.getStatus().value()).isEqualTo(400);
				assertThat(ex.getCode()).isEqualTo("INVALID_RANGE");
				assertThat(ex.getMessage()).isEqualTo("조회 시작일이 종료일보다 늦습니다.");
				assertThat(ex.getDetails()).containsKey("fields");
			});
	}

	@Test
	@DisplayName("ROC-185: 404 JOB_NOT_FOUND는 AI 코드 그대로 전달한다")
	void relaysJobNotFound() {
		this.ai.respond("GET", JOB_PATH, 404,
				"{\"error\":{\"code\":\"JOB_NOT_FOUND\",\"message\":\"작업이 없거나 보관 기간이 지났습니다.\","
						+ "\"requestId\":\"req_ai\",\"details\":{}}}");

		assertThatThrownBy(() -> client(TOKEN).getJob(JOB_ID, REQUEST_ID))
			.isInstanceOfSatisfying(ForwardedErrorException.class, (ex) -> {
				assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
				assertThat(ex.getCode()).isEqualTo("JOB_NOT_FOUND");
				assertThat(ex.getDetails()).isEmpty();
			});
	}

	@Test
	@DisplayName("ROC-185: 503 AI_BUDGET_EXCEEDED도 AI 코드 그대로 전달한다(details 없으면 빈 맵)")
	void relaysBudgetExceeded() {
		this.ai.respond("POST", INSIGHTS, 503,
				"{\"error\":{\"code\":\"AI_BUDGET_EXCEEDED\",\"message\":\"AI 월 예산 상한에 도달했습니다.\","
						+ "\"requestId\":\"req_ai\"}}");

		assertThatThrownBy(() -> client(TOKEN).submit("/insights", insightBody(), REQUEST_ID))
			.isInstanceOfSatisfying(ForwardedErrorException.class, (ex) -> {
				assertThat(ex.getStatus().value()).isEqualTo(503);
				assertThat(ex.getCode()).isEqualTo("AI_BUDGET_EXCEEDED");
				assertThat(ex.getDetails()).isEmpty();
			});
	}

	@Test
	@DisplayName("ROC-185: AI의 500 INTERNAL_ERROR도 그대로 전달한다")
	void relaysServerErrors() {
		this.ai.respond("POST", INSIGHTS, 500,
				"{\"error\":{\"code\":\"INTERNAL_ERROR\",\"message\":\"서버 내부 오류가 발생했습니다.\","
						+ "\"requestId\":\"req_ai\",\"details\":{}}}");

		assertThatThrownBy(() -> client(TOKEN).submit("/insights", insightBody(), REQUEST_ID))
			.isInstanceOfSatisfying(ForwardedErrorException.class, (ex) -> {
				assertThat(ex.getStatus().value()).isEqualTo(500);
				assertThat(ex.getCode()).isEqualTo("INTERNAL_ERROR");
			});
	}

	@Test
	@DisplayName("ROC-185: AI의 401(서비스 간 인증 실패)은 503 AI_UNAVAILABLE로 바꾸고 원래 상태·code를 WARN으로 남긴다")
	void unauthorizedFromAiBecomesUnavailable(CapturedOutput output) {
		this.ai.respond("POST", INSIGHTS, 401,
				"{\"error\":{\"code\":\"UNAUTHORIZED\",\"message\":\"서비스 토큰이 올바르지 않습니다.\","
						+ "\"requestId\":\"req_ai\",\"details\":{}}}");

		expectUnavailable(() -> client(TOKEN).submit("/insights", insightBody(), REQUEST_ID));

		assertThat(output.getAll()).contains("WARN").contains("status=401").contains("code=UNAUTHORIZED").contains(REQUEST_ID);
		assertThat(output.getAll()).doesNotContain(TOKEN);
	}

	@Test
	@DisplayName("ROC-185: AI의 403도 503 AI_UNAVAILABLE로 바꾸고, 응답 본문이 공통 형식이 아니어도 같다")
	void forbiddenFromAiBecomesUnavailable(CapturedOutput output) {
		this.ai.respond("GET", JOB_PATH, 403,
				"{\"error\":{\"code\":\"FORBIDDEN\",\"message\":\"접근 권한이 없습니다.\",\"requestId\":\"req_ai\"}}");
		expectUnavailable(() -> client(TOKEN).getJob(JOB_ID, REQUEST_ID));
		assertThat(output.getAll()).contains("status=403").contains("code=FORBIDDEN");

		this.ai.respond("GET", JOB_PATH, 401, "{\"detail\":\"Unauthorized\"}");
		expectUnavailable(() -> client(TOKEN).getJob(JOB_ID, REQUEST_ID));
		assertThat(output.getAll()).contains("status=401");
	}

	@Test
	@DisplayName("ROC-185: 503 AI_UNAVAILABLE 응답의 메시지는 AI 것을 그대로 전달한다")
	void relaysAiOwnUnavailableMessage() {
		this.ai.respond("GET", JOB_PATH, 503,
				"{\"error\":{\"code\":\"AI_UNAVAILABLE\",\"message\":\"LLM 응답 오류로 3번 시도 모두 실패했습니다.\","
						+ "\"requestId\":\"req_ai\",\"details\":{\"traceId\":\"run-1\",\"attempts\":3}}}");

		assertThatThrownBy(() -> client(TOKEN).getJob(JOB_ID, REQUEST_ID))
			.isInstanceOfSatisfying(ForwardedErrorException.class, (ex) -> {
				assertThat(ex.getCode()).isEqualTo("AI_UNAVAILABLE");
				assertThat(ex.getMessage()).isEqualTo("LLM 응답 오류로 3번 시도 모두 실패했습니다.");
				assertThat(ex.getDetails()).containsEntry("attempts", 3);
			});
	}

	// ---- 형식을 알 수 없는 응답, 연결 실패, 주소 미설정 ----

	@Test
	@DisplayName("ROC-185: JSON이 아닌 5xx, error가 없는 JSON, 형식에 맞지 않는 code는 503 AI_UNAVAILABLE이다")
	void unrecognizedErrorBodiesBecomeUnavailable() {
		this.ai.respondWithContentType("POST", INSIGHTS, 502, "<html>Bad Gateway</html>", "text/html");
		expectUnavailable(() -> client(TOKEN).submit("/insights", insightBody(), REQUEST_ID));

		this.ai.respond("POST", INSIGHTS, 500, "");
		expectUnavailable(() -> client(TOKEN).submit("/insights", insightBody(), REQUEST_ID));

		this.ai.respond("POST", INSIGHTS, 422, "{\"detail\":[{\"loc\":[\"body\"],\"msg\":\"field required\"}]}");
		expectUnavailable(() -> client(TOKEN).submit("/insights", insightBody(), REQUEST_ID));

		this.ai.respond("POST", INSIGHTS, 400, "{\"error\":\"not-an-object\"}");
		expectUnavailable(() -> client(TOKEN).submit("/insights", insightBody(), REQUEST_ID));

		this.ai.respond("POST", INSIGHTS, 400, "{\"error\":{\"code\":\"bad code!\",\"message\":\"x\"}}");
		expectUnavailable(() -> client(TOKEN).submit("/insights", insightBody(), REQUEST_ID));

		this.ai.respond("POST", INSIGHTS, 302, "{\"error\":{\"code\":\"MOVED\",\"message\":\"x\"}}");
		expectUnavailable(() -> client(TOKEN).submit("/insights", insightBody(), REQUEST_ID));
	}

	@Test
	@DisplayName("ROC-185: 2xx인데 JSON 객체가 아니면 503 AI_UNAVAILABLE이다")
	void successWithoutJsonObjectBecomesUnavailable() {
		this.ai.respondWithContentType("GET", JOB_PATH, 200, "ok", "text/plain");
		expectUnavailable(() -> client(TOKEN).getJob(JOB_ID, REQUEST_ID));

		this.ai.respond("GET", JOB_PATH, 200, "[1,2]");
		expectUnavailable(() -> client(TOKEN).getJob(JOB_ID, REQUEST_ID));

		// WAITING은 1차 분석(ROC-195)이 쓰는 상태라 이제 아는 값이다. 계약에 없는 상태는 여전히 형식 이상이다.
		this.ai.respond("GET", JOB_PATH, 200, "{\"jobId\":\"" + JOB_ID + "\",\"type\":\"insight\",\"status\":\"PAUSED\"}");
		expectUnavailable(() -> client(TOKEN).getJob(JOB_ID, REQUEST_ID));
	}

	// ---- 이어 가기 입력(ROC-195) ----

	@Test
	@DisplayName("ROC-195: 작업 조회의 WAITING(1차 분석이 네이버 결과를 기다림)을 진행 중 상태로 읽고 결과(1차 결과)도 읽는다")
	void getJobReadsWaiting() {
		this.ai.respond("GET", JOB_PATH, 200, "{\"jobId\":\"" + JOB_ID
				+ "\",\"type\":\"idea_analysis\",\"status\":\"WAITING\",\"result\":{\"elements\":[]},\"expiresAt\":\"2026-11-04T03:30:00+00:00\"}");

		AiJob job = client(TOKEN).getJob(JOB_ID, REQUEST_ID);

		assertThat(job.status()).isEqualTo(AiJobStatus.WAITING);
		assertThat(job.result().get("elements").isArray()).isTrue();
	}

	@Test
	@DisplayName("ROC-195: sendToJob은 POST /ai/v1{resource}/{jobId}{action}에 본문·X-Request-Id·토큰을 실어 보내고 응답 status를 돌려준다")
	void sendToJobPostsToJobAction() {
		String path = "/ai/v1/idea-analyses/" + JOB_ID + "/naver-results";
		this.ai.respond("POST", path, 202,
				"{\"jobId\":\"" + JOB_ID + "\",\"type\":\"idea_analysis\",\"status\":\"RUNNING\"}");

		AiJobStatus status = client(TOKEN).sendToJob("/idea-analyses", JOB_ID, "/naver-results", Map.of("a", 1),
				REQUEST_ID);

		assertThat(status).isEqualTo(AiJobStatus.RUNNING);
		List<RecordedRequest> requests = this.ai.requests("POST", path);
		assertThat(requests).hasSize(1);
		assertThat(requests.get(0).body()).isEqualTo("{\"a\":1}");
		assertThat(requests.get(0).header("X-Request-Id")).isEqualTo(REQUEST_ID);
		assertThat(requests.get(0).header("Authorization")).isEqualTo("Bearer " + TOKEN);
	}

	@Test
	@DisplayName("ROC-195: sendToJob의 409(JOB_NOT_WAITING 등)는 code 그대로 전달하고, 경로·jobId 규칙을 어기면 호출하지 않는다")
	void sendToJobForwardsErrorsAndRejectsBadPaths() {
		String path = "/ai/v1/idea-analyses/" + JOB_ID + "/naver-results";
		this.ai.respond("POST", path, 409,
				"{\"error\":{\"code\":\"JOB_NOT_WAITING\",\"message\":\"x\",\"details\":{\"status\":\"RUNNING\"}}}");

		assertThatThrownBy(() -> client(TOKEN).sendToJob("/idea-analyses", JOB_ID, "/naver-results", Map.of(),
				REQUEST_ID))
			.isInstanceOfSatisfying(ForwardedErrorException.class, (ex) -> {
				assertThat(ex.getStatus().value()).isEqualTo(409);
				assertThat(ex.getCode()).isEqualTo("JOB_NOT_WAITING");
			});
		assertThatThrownBy(() -> client(TOKEN).sendToJob("/idea-analyses", "../x", "/naver-results", Map.of(),
				REQUEST_ID))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> client(TOKEN).sendToJob("/idea-analyses", JOB_ID, "naver-results?x", Map.of(),
				REQUEST_ID))
			.isInstanceOf(IllegalArgumentException.class);
		assertThat(this.ai.requests()).hasSize(1);
	}

	@Test
	@DisplayName("ROC-185: 연결할 수 없으면 503 AI_UNAVAILABLE이다")
	void connectionFailureBecomesUnavailable() {
		AiServerClient client = client(TOKEN);
		this.ai.stop();

		expectUnavailable(() -> client.submit("/insights", insightBody(), REQUEST_ID));
	}

	@Test
	@DisplayName("ROC-185: 응답을 쓰지 않고 연결을 끊으면 503 AI_UNAVAILABLE이고, 접수 POST는 다시 보내지 않는다")
	void droppedConnectionBecomesUnavailableAndPostIsNotResent() {
		this.ai.dropConnection("POST", INSIGHTS);

		expectUnavailable(() -> client(TOKEN).submit("/insights", insightBody(), REQUEST_ID));

		assertThat(this.ai.requests()).extracting(RecordedRequest::method).containsExactly("POST");
	}

	@Test
	@DisplayName("ROC-185: 연결이 끊겨도 작업 조회(GET)는 503 AI_UNAVAILABLE이다 — 읽기 전용 GET은 JDK HttpClient가 한 번 더 보낼 수 있다")
	void droppedConnectionOnGetBecomesUnavailable() {
		this.ai.dropConnection("GET", JOB_PATH);

		expectUnavailable(() -> client(TOKEN).getJob(JOB_ID, REQUEST_ID));

		// 애플리케이션은 재시도하지 않는다. JDK HttpClient가 응답 바이트를 하나도 못 받은 멱등 요청(GET)을 한 번 다시 보내는 것은
		// 막을 수 없어 최대 2번까지 본다(docs/adr/2026-11-04-ai-server-client.md). 접수 POST는 위 테스트처럼 다시 보내지 않는다.
		assertThat(this.ai.requests()).hasSizeBetween(1, 2)
			.allSatisfy((request) -> assertThat(request.method()).isEqualTo("GET"));
	}

	@Test
	@DisplayName("ROC-185: 주소가 비어 있어도 클라이언트는 만들어지고, 호출하면 연결 없이 503 AI_UNAVAILABLE이다")
	void blankBaseUrlFailsOnlyWhenCalled() {
		AiServerClient client = new AiServerClient(new AiProperties("", TOKEN, Duration.ofSeconds(3), Duration.ofSeconds(5)));

		expectUnavailable(() -> client.submit("/insights", insightBody(), REQUEST_ID));
		expectUnavailable(() -> client.getJob(JOB_ID, REQUEST_ID));
		assertThat(this.ai.requests()).isEmpty();
	}

	// ---- 시간 상한과 재시도 없음 ----

	@Test
	@DisplayName("ROC-185: 응답 시간이 읽기 제한을 넘으면 504 AI_TIMEOUT이고 요청은 한 번뿐이다(재시도 없음)")
	void responseTimeoutBecomesGatewayTimeoutWithoutRetry() {
		this.ai.respondAfter("POST", INSIGHTS, 202, "{\"jobId\":\"" + JOB_ID + "\",\"type\":\"insight\",\"status\":\"CREATED\"}",
				SHORT_READ_TIMEOUT.toMillis() * 5);
		this.ai.respondAfter("GET", JOB_PATH, 200, "{\"jobId\":\"" + JOB_ID + "\",\"type\":\"insight\",\"status\":\"RUNNING\"}",
				SHORT_READ_TIMEOUT.toMillis() * 5);
		AiServerClient client = client(TOKEN, SHORT_READ_TIMEOUT);

		expectTimeout(() -> client.submit("/insights", insightBody(), REQUEST_ID));
		expectTimeout(() -> client.getJob(JOB_ID, REQUEST_ID));

		assertThat(this.ai.requests()).extracting(RecordedRequest::method).containsExactly("POST", "GET");
	}

	@Test
	@DisplayName("ROC-185: 헤더는 바로 오고 본문이 늦어도 호출 전체가 읽기 제한 안에 504 AI_TIMEOUT으로 끝난다")
	void slowBodyIsBoundedByReadTimeout() {
		this.ai.respondWithSlowBody("GET", JOB_PATH, 200,
				"{\"jobId\":\"" + JOB_ID + "\",\"type\":\"insight\",\"status\":\"RUNNING\"}",
				SHORT_READ_TIMEOUT.toMillis() * 5);
		AiServerClient client = client(TOKEN, SHORT_READ_TIMEOUT);

		long started = System.nanoTime();
		expectTimeout(() -> client.getJob(JOB_ID, REQUEST_ID));
		Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

		// 본문 지연(읽기 제한의 5배)을 기다리지 않고 끝나면 된다. 정확한 시간은 CI에서 흔들려 비교하지 않는다.
		assertThat(elapsed).isLessThan(SHORT_READ_TIMEOUT.multipliedBy(5));
	}

	@Test
	@DisplayName("ROC-185: 시간 초과 판정 — 시간 초과 예외 또는 읽기 제한 이상 걸린 I/O 오류만 504이고, 연결 실패·연결 시간 초과는 아니다")
	void classifiesResponseTimeout() {
		Duration read = Duration.ofSeconds(5);
		Duration quick = Duration.ofMillis(10);
		Duration slow = Duration.ofSeconds(6);

		assertThat(AiServerClient.isResponseTimeout(new ResourceAccessException("io", new HttpTimeoutException("t")),
				quick, read))
			.isTrue();
		assertThat(AiServerClient.isResponseTimeout(
				new ResourceAccessException("io", new SocketTimeoutException("t")), quick, read))
			.isTrue();
		// 헤더 뒤 본문이 늦어 Spring이 응답을 취소한 경우: 시간 초과 예외 없이 일반 IOException("closed")가 난다.
		assertThat(AiServerClient.isResponseTimeout(new ResourceAccessException("io", new IOException("closed")),
				slow, read))
			.isTrue();
		assertThat(AiServerClient.isResponseTimeout(new ResourceAccessException("io", new IOException("closed")),
				quick, read))
			.isFalse();
		assertThat(AiServerClient.isResponseTimeout(
				new ResourceAccessException("io", new HttpConnectTimeoutException("t")), slow, read))
			.isFalse();
		assertThat(AiServerClient.isResponseTimeout(
				new ResourceAccessException("io", new ConnectException()), slow, read))
			.isFalse();
		// 연결은 됐는데 read-timeout 이상 기다린 뒤 끊긴 비연결 오류(연결 재설정 등)는 504다. 빨리 끊긴 것은 503이다.
		assertThat(AiServerClient.isResponseTimeout(
				new ResourceAccessException("io", new SocketException("Connection reset")), slow, read))
			.isTrue();
		assertThat(AiServerClient.isResponseTimeout(
				new ResourceAccessException("io", new SocketException("Connection reset")), quick, read))
			.isFalse();
		// TLS 핸드셰이크·인증서 오류는 연결 실패 계열이라 오래 걸려도 504가 아니다.
		assertThat(AiServerClient.isResponseTimeout(
				new ResourceAccessException("io", new SSLException("handshake failed")), slow, read))
			.isFalse();
	}

	@Test
	@DisplayName("ROC-185: AI가 오류를 돌려줘도 재시도하지 않아 요청은 한 번뿐이다")
	void doesNotRetryOnErrorResponses() {
		this.ai.respond("POST", INSIGHTS, 503,
				"{\"error\":{\"code\":\"AI_UNAVAILABLE\",\"message\":\"x\",\"requestId\":\"r\",\"details\":{}}}");
		this.ai.respond("GET", JOB_PATH, 500, "{}");

		assertThatThrownBy(() -> client(TOKEN).submit("/insights", insightBody(), REQUEST_ID))
			.isInstanceOf(ForwardedErrorException.class);
		assertThatThrownBy(() -> client(TOKEN).getJob(JOB_ID, REQUEST_ID)).isInstanceOf(BusinessException.class);

		assertThat(this.ai.requests()).hasSize(2);
	}

	// ---- 리다이렉트·큰 응답 ----

	@Test
	@DisplayName("ROC-185: 302 리다이렉트는 따라가지 않아 요청은 한 번뿐이고, 다른 경로로 Authorization을 포함해 아무것도 가지 않는다")
	void doesNotFollowRedirects() {
		String location = this.ai.baseUrl() + "/ai/v1/elsewhere";
		this.ai.respondWithHeaders("POST", INSIGHTS, 302, "", Map.of("Location", location));
		this.ai.respondWithHeaders("GET", JOB_PATH, 302, "", Map.of("Location", location));
		this.ai.respond("POST", "/ai/v1/elsewhere", 202,
				"{\"jobId\":\"" + JOB_ID + "\",\"type\":\"insight\",\"status\":\"CREATED\"}");
		this.ai.respond("GET", "/ai/v1/elsewhere", 200,
				"{\"jobId\":\"" + JOB_ID + "\",\"type\":\"insight\",\"status\":\"RUNNING\"}");
		AiServerClient client = client(TOKEN);

		expectUnavailable(() -> client.submit("/insights", insightBody(), REQUEST_ID));
		expectUnavailable(() -> client.getJob(JOB_ID, REQUEST_ID));

		assertThat(this.ai.requests()).extracting(RecordedRequest::path).containsExactly(INSIGHTS, JOB_PATH);
	}

	@Test
	@DisplayName("ROC-185: 응답 본문이 1MiB를 넘으면 형식 이상이라 503 AI_UNAVAILABLE이고, 그 이하는 읽는다")
	void rejectsResponseBodyOverOneMebibyte() {
		String head = "{\"jobId\":\"" + JOB_ID
				+ "\",\"type\":\"insight\",\"status\":\"COMPLETED\",\"result\":\"";
		this.ai.respond("GET", JOB_PATH, 200, head + "x".repeat(1024 * 1024) + "\"}");
		expectUnavailable(() -> client(TOKEN).getJob(JOB_ID, REQUEST_ID));

		this.ai.respond("GET", JOB_PATH, 200, head + "x".repeat(512 * 1024) + "\"}");
		assertThat(client(TOKEN).getJob(JOB_ID, REQUEST_ID).result().stringValue()).hasSize(512 * 1024);
	}

	@Test
	@DisplayName("ROC-303: 호출마다 응답 상한을 넘겨 올릴 수 있다. 기본(1MiB)보다 큰 응답을 그 상한 안에서 읽고, 상한을 넘으면 503이며 WARN 로그에는 상한만 남기고 본문은 남기지 않는다")
	void perCallResponseLimit(CapturedOutput output) {
		String head = "{\"jobId\":\"" + JOB_ID + "\",\"type\":\"image_draft\",\"status\":\"COMPLETED\",\"result\":\"";
		int limit = 4 * 1024 * 1024;
		this.ai.respond("GET", JOB_PATH, 200, head + "x".repeat(2 * 1024 * 1024) + "\"}");
		assertThat(client(TOKEN).getJob(JOB_ID, REQUEST_ID, limit).result().stringValue()).hasSize(2 * 1024 * 1024);
		// 호출마다 상한을 주지 않으면 지금까지처럼 1MiB다.
		expectUnavailable(() -> client(TOKEN).getJob(JOB_ID, REQUEST_ID));

		this.ai.respond("GET", JOB_PATH, 200, head + "SECRETBODY" + "x".repeat(limit) + "\"}");
		expectUnavailable(() -> client(TOKEN).getJob(JOB_ID, REQUEST_ID, limit));
		assertThat(output.getAll()).contains("operation=getJob").contains("limitBytes=" + limit).doesNotContain("SECRETBODY");
	}

	@Test
	@DisplayName("ROC-303: 응답 상한이 int 최대여도 상한+1을 읽다 넘치지 않고 작은 응답을 정상으로 읽는다")
	void perCallResponseLimitOfIntMaxDoesNotOverflow() {
		this.ai.respond("GET", JOB_PATH, 200,
				"{\"jobId\":\"" + JOB_ID + "\",\"type\":\"image_draft\",\"status\":\"RUNNING\"}");

		assertThat(client(TOKEN).getJob(JOB_ID, REQUEST_ID, Integer.MAX_VALUE).status())
			.isEqualTo(com.naeilmarket.rocket.ai.client.AiJobStatus.RUNNING);
	}

	@Test
	@DisplayName("ROC-303: 호출마다 주는 응답 상한은 1 이상이어야 한다")
	void perCallResponseLimitMustBePositive() {
		org.assertj.core.api.Assertions
			.assertThatThrownBy(() -> client(TOKEN).getJob(JOB_ID, REQUEST_ID, 0))
			.isInstanceOf(IllegalArgumentException.class);
	}

	// ---- 전달하는 오류의 message·details 제한 ----

	@Test
	@DisplayName("ROC-185: 전달하는 오류의 details가 8192바이트를 넘으면 traceId·attempts만 남기고, 8192바이트는 그대로 둔다")
	void shrinksOversizedDetails() {
		String exact = "x".repeat(8192 - "{\"k\":\"\"}".length());
		stubForwarded(400, "{\"k\":\"" + exact + "\"}");
		assertThat(forwarded().getDetails()).containsOnlyKeys("k");

		stubForwarded(400, "{\"traceId\":\"run-1\",\"attempts\":3,\"k\":\"" + "x".repeat(9000) + "\"}");
		assertThat(forwarded().getDetails()).containsOnlyKeys("traceId", "attempts")
			.containsEntry("traceId", "run-1")
			.containsEntry("attempts", 3);

		stubForwarded(400, "{\"k\":\"" + "x".repeat(exact.length() + 1) + "\"}");
		assertThat(forwarded().getDetails()).isEmpty();
	}

	@Test
	@DisplayName("ROC-185: details 중첩이 5단계를 넘으면 traceId·attempts만 남기고, 5단계는 그대로 둔다")
	void shrinksDeeplyNestedDetails() {
		stubForwarded(400, "{\"a\":{\"b\":{\"c\":{\"d\":{\"e\":1}}}}}");
		assertThat(forwarded().getDetails()).containsOnlyKeys("a");

		stubForwarded(400, "{\"traceId\":\"run-2\",\"a\":{\"b\":{\"c\":{\"d\":{\"e\":{\"f\":1}}}}}}");
		assertThat(forwarded().getDetails()).containsOnlyKeys("traceId").containsEntry("traceId", "run-2");

		stubForwarded(400, "{\"a\":[[[[[[1]]]]]]}");
		assertThat(forwarded().getDetails()).isEmpty();
	}

	@Test
	@DisplayName("ROC-185: details가 {}·null·객체가 아니거나 없으면 빈 객체다")
	void emptyDetailsVariants() {
		for (String details : List.of("{}", "null", "[1]", "\"text\"")) {
			stubForwarded(400, details);
			assertThat(forwarded().getDetails()).isEmpty();
		}
		this.ai.respond("POST", INSIGHTS, 400, "{\"error\":{\"code\":\"INVALID_RANGE\",\"message\":\"m\"}}");
		assertThat(forwarded().getDetails()).isEmpty();
	}

	@Test
	@DisplayName("ROC-185: message는 코드 포인트 500자에서 자르고(이모지 중간에서 자르지 않음), 없거나 비면 기본 문구를 쓴다")
	void limitsMessageByCodePoints() {
		stubMessage("a".repeat(500));
		assertThat(forwarded().getMessage()).hasSize(500);

		stubMessage("a".repeat(501));
		assertThat(forwarded().getMessage()).isEqualTo("a".repeat(500));

		String emoji = new String(Character.toChars(0x1F600));
		stubMessage("a".repeat(499) + emoji + "b");
		String cut = forwarded().getMessage();
		assertThat(cut.codePointCount(0, cut.length())).isEqualTo(500);
		assertThat(cut).endsWith(emoji).doesNotEndWith("b");

		stubMessage(emoji.repeat(500));
		assertThat(forwarded().getMessage()).isEqualTo(emoji.repeat(500));

		this.ai.respond("POST", INSIGHTS, 400, "{\"error\":{\"code\":\"INVALID_RANGE\",\"details\":{}}}");
		assertThat(forwarded().getMessage()).isEqualTo("AI 서버에서 오류가 발생했습니다.");
		stubMessage("  ");
		assertThat(forwarded().getMessage()).isEqualTo("AI 서버에서 오류가 발생했습니다.");
	}

	@Test
	@DisplayName("ROC-185: FAILED 작업의 error에도 같은 message·details 제한을 적용한다")
	void limitsJobErrorLikeForwardedErrors() {
		this.ai.respond("GET", JOB_PATH, 200,
				"{\"jobId\":\"" + JOB_ID + "\",\"type\":\"insight\",\"status\":\"FAILED\","
						+ "\"error\":{\"code\":\"INSIGHT_VALIDATION_FAILED\",\"message\":\"" + "m".repeat(600)
						+ "\",\"details\":{\"attempts\":3,\"blob\":\"" + "x".repeat(9000) + "\"}}}");

		AiJobError error = client(TOKEN).getJob(JOB_ID, REQUEST_ID).error();

		assertThat(error.message()).isEqualTo("m".repeat(500));
		assertThat(error.details()).containsOnlyKeys("attempts").containsEntry("attempts", 3);
	}

	// ---- 토큰 비노출 ----

	@Test
	@DisplayName("ROC-185: 어떤 실패에서도 서비스 토큰이 로그·예외 메시지·예외 문자열에 없다")
	void tokenNeverAppearsInLogsOrExceptions(CapturedOutput output) {
		this.ai.respond("POST", INSIGHTS, 401, "{\"error\":{\"code\":\"UNAUTHORIZED\",\"message\":\"Bearer " + "bad\"}}");
		this.ai.respond("GET", JOB_PATH, 500, "<html>boom</html>");
		List<Throwable> failures = new ArrayList<>();
		failures.add(catchFailure(() -> client(TOKEN).submit("/insights", insightBody(), REQUEST_ID)));
		failures.add(catchFailure(() -> client(TOKEN).getJob(JOB_ID, REQUEST_ID)));
		this.ai.respondAfter("GET", JOB_PATH, 200, "{}", SHORT_READ_TIMEOUT.toMillis() * 5);
		failures.add(catchFailure(() -> client(TOKEN, SHORT_READ_TIMEOUT).getJob(JOB_ID, REQUEST_ID)));
		this.ai.stop();
		failures.add(catchFailure(() -> client(TOKEN).getJob(JOB_ID, REQUEST_ID)));
		failures.add(catchFailure(() -> new AiServerClient(
				new AiProperties("", TOKEN, Duration.ofSeconds(3), Duration.ofSeconds(5))).getJob(JOB_ID, REQUEST_ID)));

		assertThat(failures).hasSize(5).doesNotContainNull();
		for (Throwable failure : failures) {
			for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
				assertThat(String.valueOf(cause.getMessage())).doesNotContain(TOKEN);
				assertThat(cause.toString()).doesNotContain(TOKEN);
			}
		}
		assertThat(output.getAll()).doesNotContain(TOKEN);
	}

	// ---- 도우미 ----

	private AiServerClient client(String token) {
		return client(token, Duration.ofSeconds(5));
	}

	private AiServerClient client(String token, Duration readTimeout) {
		return new AiServerClient(new AiProperties(this.ai.baseUrl(), token, Duration.ofSeconds(3), readTimeout));
	}

	private void stubAccepted() {
		this.ai.respond("POST", INSIGHTS, 202,
				"{\"jobId\":\"" + JOB_ID + "\",\"type\":\"insight\",\"status\":\"CREATED\"}");
	}

	private void stubForwarded(int status, String details) {
		this.ai.respond("POST", INSIGHTS, status,
				"{\"error\":{\"code\":\"INVALID_RANGE\",\"message\":\"m\",\"details\":" + details + "}}");
	}

	private void stubMessage(String message) {
		this.ai.respond("POST", INSIGHTS, 400,
				"{\"error\":{\"code\":\"INVALID_RANGE\",\"message\":\"" + message + "\",\"details\":{}}}");
	}

	/** 접수 POST가 던지는 {@link ForwardedErrorException}을 잡는다. */
	private ForwardedErrorException forwarded() {
		try {
			client(TOKEN).submit("/insights", insightBody(), REQUEST_ID);
		}
		catch (ForwardedErrorException ex) {
			return ex;
		}
		throw new AssertionError("ForwardedErrorException was not thrown");
	}

	private RecordedRequest onlyRequest() {
		assertThat(this.ai.requests()).hasSize(1);
		return this.ai.requests().get(0);
	}

	private static InsightBody insightBody() {
		return new InsightBody("p-1", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 7), "day");
	}

	private static Throwable catchFailure(Runnable call) {
		try {
			call.run();
		}
		catch (RuntimeException ex) {
			return ex;
		}
		return null;
	}

	private static void expectUnavailable(Runnable call) {
		assertThatThrownBy(call::run).isInstanceOfSatisfying(BusinessException.class, (ex) -> {
			assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.AI_UNAVAILABLE);
			assertThat(ex.getErrorCode().status().value()).isEqualTo(503);
			assertThat(ex.getMessage()).isEqualTo("AI 서버에 연결하지 못했습니다. 잠시 후 다시 시도해 주세요.");
			assertThat(ex.getDetails()).isEmpty();
		});
	}

	private static void expectTimeout(Runnable call) {
		assertThatThrownBy(call::run).isInstanceOfSatisfying(BusinessException.class, (ex) -> {
			assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.AI_TIMEOUT);
			assertThat(ex.getErrorCode().status().value()).isEqualTo(504);
		});
	}

	/** 인사이트 요청처럼 생긴 임의의 본문. 실제 입력 형식은 ROC-186·187이 정한다. */
	private record InsightBody(String productId, LocalDate from, LocalDate to, String unit) {

	}

}
