package com.naeilmarket.rocket.aijob.controller;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.web.RequestIdFilter;
import com.naeilmarket.rocket.support.FakeAiServer.RecordedRequest;
import com.naeilmarket.rocket.support.FakeAiServerApiTestSupport;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-196: AI 작업 조회 {@code GET /api/v1/ai-jobs/{jobId}}(API 명세서 §12, 공통 ADR-013·014·043). 작업은 설명 초안 접수로 만들고,
 * 진행 중이면 조회할 때 가짜 AI 서버에서 새로 받아 오는지, 끝난 작업은 AI를 부르지 않는지, 소유·보관 기간·AI 404를 확인한다.
 */
@ExtendWith(OutputCaptureExtension.class)
class AiJobApiTests extends FakeAiServerApiTestSupport {

	private static final String AI_JOBS = "/api/v1/ai-jobs/";

	private static final String ISO_UTC = "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z$";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Test
	@DisplayName("ROC-196: 진행 중이면 AI에서 새로 받아 { jobId, type, status, traceId(null 포함), createdAt }을 주고, 완료되면 result를 그대로 준 뒤 더는 AI를 부르지 않는다")
	void runningThenCompleted() throws Exception {
		UUID companyId = insertCompany();
		Job job = createJob(companyId);

		AI.respond("GET", job.aiPath(), 200,
				"{\"jobId\":\"" + job.aiJobId() + "\",\"type\":\"intro_draft\",\"status\":\"RUNNING\"}");
		MvcResult running = find(companyId, job.jobId()).andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(5))
			.andExpect(jsonPath("$.jobId").value(job.jobId()))
			.andExpect(jsonPath("$.type").value("intro_draft"))
			.andExpect(jsonPath("$.status").value("RUNNING"))
			.andExpect(jsonPath("$.traceId").isEmpty())
			.andExpect(jsonPath("$.createdAt").value(org.hamcrest.Matchers.matchesPattern(ISO_UTC)))
			.andReturn();
		List<RecordedRequest> polls = aiPolls(job);
		assertThat(polls).hasSize(1);
		assertThat(polls.get(0).header(RequestIdFilter.HEADER))
			.isEqualTo(running.getResponse().getHeader(RequestIdFilter.HEADER));

		String result = "{\"description\":\"바삭한 귀리 그래놀라\",\"productCheck\":{\"result\":\"pass\",\"hits\":[]},"
				+ "\"unknownNumbers\":[\"70%\"],\"traceId\":\"run-1\"}";
		AI.respond("GET", job.aiPath(), 200, "{\"jobId\":\"" + job.aiJobId()
				+ "\",\"type\":\"intro_draft\",\"status\":\"COMPLETED\",\"traceId\":\"run-1\",\"result\":" + result + "}");
		MvcResult completed = find(companyId, job.jobId()).andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(6))
			.andExpect(jsonPath("$.status").value("COMPLETED"))
			.andExpect(jsonPath("$.traceId").value("run-1"))
			.andExpect(jsonPath("$.error").doesNotExist())
			.andReturn();
		assertThat(JSON.readTree(completed.getResponse().getContentAsString()).get("result"))
			.isEqualTo(JSON.readTree(result));

		// 끝난 작업은 AI를 다시 부르지 않고 저장값을 준다.
		AI.respond("GET", job.aiPath(), 500, "{}");
		find(companyId, job.jobId()).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
		assertThat(aiPolls(job)).hasSize(2);
	}

	@Test
	@DisplayName("ROC-196: 실패하면 error { code, message, details }를 주고, FAILED로 바뀐 순간 한 번만 WARN(jobId·type·traceId·code·attempts)을 남긴다")
	void failedLogsOnce(CapturedOutput output) throws Exception {
		UUID companyId = insertCompany();
		Job job = createJob(companyId);
		AI.respond("GET", job.aiPath(), 200, "{\"jobId\":\"" + job.aiJobId()
				+ "\",\"type\":\"intro_draft\",\"status\":\"FAILED\",\"traceId\":\"run-f\",\"error\":{\"code\":\"AI_UNAVAILABLE\","
				+ "\"message\":\"LLM 비밀 사유\",\"details\":{\"traceId\":\"run-f\",\"attempts\":3}}}");

		for (int i = 0; i < 2; i++) {
			find(companyId, job.jobId()).andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(6))
				.andExpect(jsonPath("$.status").value("FAILED"))
				.andExpect(jsonPath("$.result").doesNotExist())
				.andExpect(jsonPath("$.error.code").value("AI_UNAVAILABLE"))
				.andExpect(jsonPath("$.error.message").value("LLM 비밀 사유"))
				.andExpect(jsonPath("$.error.details.attempts").value(3));
		}

		assertThat(aiPolls(job)).hasSize(1);
		String logs = output.getAll();
		String alert = "AI job failed (operator alert): jobId=" + job.jobId() + " type=intro_draft traceId=run-f "
				+ "code=AI_UNAVAILABLE attempts=3";
		assertThat(logs).contains(alert).doesNotContain("LLM 비밀 사유").doesNotContain(companyId.toString());
		assertThat(logs.split(java.util.regex.Pattern.quote(alert), -1)).hasSize(2);
	}

	@Test
	@DisplayName("ROC-196: 다른 기업의 작업이면 403 FORBIDDEN_COMPANY이고 결과를 주지 않으며 AI도 부르지 않는다")
	void otherCompanyForbidden() throws Exception {
		Job job = createJob(insertCompany());

		MvcResult result = find(insertCompany(), job.jobId()).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.error.code").value("FORBIDDEN_COMPANY"))
			.andReturn();
		assertThat(result.getResponse().getContentAsString()).doesNotContain(job.jobId()).doesNotContain("intro_draft");
		assertThat(aiPolls(job)).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "job_aaaaaaaaaaaaaaaaaaaa", "job_ABCDEFGHIJKLMNOPQRST", "job_aaaaaaaaaaaaaaaaaaaaa", "abc",
			"ai-intro-1" })
	@DisplayName("ROC-196: 없거나 모양이 틀린 jobId는 404 JOB_NOT_FOUND이고 AI를 부르지 않는다")
	void unknownJobNotFound(String jobId) throws Exception {
		assertJobNotFound(find(insertCompany(), jobId));
		assertThat(AI.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-196: 보관 기간(1시간, 마지막 갱신부터)이 지난 작업은 404 JOB_NOT_FOUND이고 AI를 부르지 않는다")
	void expiredJobNotFound() throws Exception {
		UUID companyId = insertCompany();
		Job job = createJob(companyId);
		AI.respond("GET", job.aiPath(), 200,
				"{\"jobId\":\"" + job.aiJobId() + "\",\"type\":\"intro_draft\",\"status\":\"RUNNING\"}");

		Instant created = Instant.parse(job.createdAt());
		this.clock.fixAt(created.plus(Duration.ofMinutes(59)));
		find(companyId, job.jobId()).andExpect(status().isOk());

		this.clock.fixAt(created.plus(Duration.ofMinutes(59)).plus(Duration.ofHours(1)));
		assertJobNotFound(find(companyId, job.jobId()));
		assertThat(aiPolls(job)).hasSize(1);
	}

	@Test
	@DisplayName("ROC-196: AI가 404 JOB_NOT_FOUND를 주면 그대로 전달하고 항목을 지워, 다음 조회는 AI 없이 404다")
	void aiJobNotFoundRemovesEntry() throws Exception {
		UUID companyId = insertCompany();
		Job job = createJob(companyId);
		AI.respond("GET", job.aiPath(), 404,
				"{\"error\":{\"code\":\"JOB_NOT_FOUND\",\"message\":\"AI 쪽 작업이 없습니다.\",\"details\":{}}}");

		find(companyId, job.jobId()).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.error.code").value("JOB_NOT_FOUND"))
			.andExpect(jsonPath("$.error.message").value("AI 쪽 작업이 없습니다."));
		assertJobNotFound(find(companyId, job.jobId()));
		assertThat(aiPolls(job)).hasSize(1);
	}

	@Test
	@DisplayName("ROC-196: AI 조회가 실패(503)하면 그대로 전달하고 항목은 그대로 둬 다음 조회에서 다시 받아 온다")
	void aiUnavailableKeepsEntry() throws Exception {
		UUID companyId = insertCompany();
		Job job = createJob(companyId);
		AI.respond("GET", job.aiPath(), 502, "not json");

		find(companyId, job.jobId()).andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.error.code").value("AI_UNAVAILABLE"));

		AI.respond("GET", job.aiPath(), 200, "{\"jobId\":\"" + job.aiJobId()
				+ "\",\"type\":\"intro_draft\",\"status\":\"COMPLETED\",\"traceId\":\"run-2\",\"result\":{\"description\":\"초안\"}}");
		find(companyId, job.jobId()).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("COMPLETED"))
			.andExpect(jsonPath("$.result.description").value("초안"));
	}

	@Test
	@DisplayName("ROC-196: 소비자·운영자는 403 FORBIDDEN, 비회원은 401 UNAUTHORIZED다")
	void rolesChecked() throws Exception {
		Job job = createJob(insertCompany());

		this.mvc.perform(as(get(AI_JOBS + job.jobId()), UUID.randomUUID(), AccountRole.CONSUMER))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
		this.mvc.perform(as(get(AI_JOBS + job.jobId()), UUID.randomUUID(), AccountRole.OPERATOR))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
		this.mvc.perform(get(AI_JOBS + job.jobId()))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
		assertThat(aiPolls(job)).isEmpty();
	}

	/** 설명 초안을 접수해 작업을 만든다. AI 작업 ID는 테스트마다 다르게 한다. */
	private Job createJob(UUID companyId) throws Exception {
		int leaf = insertCategoryTree("과자-" + UUID.randomUUID(), "g")[2];
		String aiJobId = "ai-" + UUID.randomUUID();
		AI.respond("POST", "/ai/v1/intro-drafts", 202,
				"{\"jobId\":\"" + aiJobId + "\",\"type\":\"intro_draft\",\"status\":\"CREATED\"}");
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("name", "그래놀라");
		body.put("categoryId", leaf);
		body.put("price", 3000);
		body.put("unitLabel", "300g");
		body.put("keyFeatures", "귀리");
		MvcResult result = this.mvc
			.perform(as(post("/api/v1/intro-drafts"), companyId, AccountRole.COMPANY)
				.contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(body)))
			.andExpect(status().isAccepted())
			.andReturn();
		String jobId = JsonPath.read(result.getResponse().getContentAsString(), "$.jobId");
		// 접수 시각은 조회 응답의 createdAt으로 읽는다(진행 중 갱신 전이라 AI를 부르는 조회가 하나 생긴다).
		AI.respond("GET", "/ai/v1/jobs/" + aiJobId, 200,
				"{\"jobId\":\"" + aiJobId + "\",\"type\":\"intro_draft\",\"status\":\"CREATED\"}");
		MvcResult created = find(companyId, jobId).andExpect(status().isOk()).andReturn();
		String createdAt = JsonPath.read(created.getResponse().getContentAsString(), "$.createdAt");
		AI.reset();
		return new Job(jobId, aiJobId, createdAt);
	}

	private ResultActions find(UUID companyId, String jobId) throws Exception {
		return this.mvc.perform(as(get(AI_JOBS + jobId), companyId, AccountRole.COMPANY));
	}

	private static List<RecordedRequest> aiPolls(Job job) {
		return AI.requests().stream().filter((request) -> request.path().equals(job.aiPath())).toList();
	}

	private static void assertJobNotFound(ResultActions result) throws Exception {
		result.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.error.code").value("JOB_NOT_FOUND"))
			.andExpect(jsonPath("$.error.message").value(ErrorCode.JOB_NOT_FOUND.message()));
	}

	private record Job(String jobId, String aiJobId, String createdAt) {

		String aiPath() {
			return "/ai/v1/jobs/" + this.aiJobId;
		}

	}

}
