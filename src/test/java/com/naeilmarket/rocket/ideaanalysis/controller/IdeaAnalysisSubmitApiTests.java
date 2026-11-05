package com.naeilmarket.rocket.ideaanalysis.controller;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.job.store.AiJobProperties;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.web.RequestIdFilter;
import com.naeilmarket.rocket.support.FakeAiServer.RecordedRequest;

import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-195: 1차 아이디어 분석 접수 {@code POST /api/v1/idea-analyses}(API 명세서 §6, ai#72)를 가짜 AI 서버까지 거쳐 확인한다. 한 줄 소개를
 * 검사하고, 네이버 분야 코드가 있는 세부 카테고리 전체를 [대, 중, 소] 경로로 AI에 보낸 뒤 AI jobId로 202를 준다.
 */
@ExtendWith(OutputCaptureExtension.class)
class IdeaAnalysisSubmitApiTests extends IdeaAnalysisApiTestSupport {

	@Autowired
	private AiJobStore aiJobStore;

	@Autowired
	private AiJobProperties aiJobProperties;

	@Test
	@DisplayName("ROC-195: 접수하면 202 { jobId, type: idea_analysis, status, statusUrl }을 주고 AI에는 앞뒤 공백을 지운 oneLiner와 코드 있는 세부 카테고리만 [대, 중, 소] 경로로 보낸다")
	void acceptsAndForwardsCategories() throws Exception {
		UUID companyId = insertCompany();
		int[] withCode = insertLeafWithCode("봉지라면-" + UUID.randomUUID());
		int[] withoutCode = insertCategoryTree("컵라면-" + UUID.randomUUID(), "g");
		int[] blankCode = insertCategoryTree("냉면-" + UUID.randomUUID(), "g");
		setNaverCode(blankCode[2], "   ");
		// 중분류에 코드가 있어도 세부 카테고리가 아니면 보내지 않는다.
		setNaverCode(withoutCode[1], randomCode());
		String aiJobId = aiAccepts("CREATED");

		MvcResult result = this.mvc
			.perform(as(post(IDEA_ANALYSES), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content("{\"oneLiner\":\"  트러플 향을 더한 짜장 봉지라면  \"}"))
			.andExpect(status().isAccepted())
			.andExpect(jsonPath("$.length()").value(4))
			.andExpect(jsonPath("$.jobId").value(aiJobId))
			.andExpect(jsonPath("$.type").value("idea_analysis"))
			.andExpect(jsonPath("$.status").value("CREATED"))
			.andExpect(jsonPath("$.statusUrl").value(AI_JOBS + aiJobId))
			.andReturn();

		List<RecordedRequest> requests = this.ai.requests();
		assertThat(requests).hasSize(1);
		RecordedRequest sent = requests.get(0);
		assertThat(sent.path()).isEqualTo(AI_SUBMIT);
		assertThat(sent.header(RequestIdFilter.HEADER)).isEqualTo(result.getResponse().getHeader(RequestIdFilter.HEADER));
		JsonNode body = JSON.readTree(sent.body());
		assertThat(body.properties()).extracting(Map.Entry::getKey).containsExactly("oneLiner", "categories");
		assertThat(body.get("oneLiner").stringValue()).isEqualTo("트러플 향을 더한 짜장 봉지라면");

		JsonNode mine = null;
		for (JsonNode category : body.get("categories")) {
			assertThat(category.get("path").size()).isEqualTo(3);
			assertThat(category.get("naverCategoryCode").stringValue()).isNotBlank();
			assertThat(category.get("id").intValue()).isNotIn(withoutCode[2], withoutCode[1], blankCode[2]);
			if (category.get("id").intValue() == withCode[2]) {
				mine = category;
			}
		}
		assertThat(mine).isNotNull();
		assertThat(mine.toString()).isEqualTo("{\"id\":" + withCode[2] + ",\"path\":[\"" + categoryName(withCode[0]) + "\",\""
				+ categoryName(withCode[1]) + "\",\"" + categoryName(withCode[2]) + "\"],\"naverCategoryCode\":\""
				+ naverCode(withCode[2]) + "\"}");
	}

	@Test
	@DisplayName("ROC-195: AI 접수 응답이 WAITING이어도 작업 조회와 같이 RUNNING으로 보인다")
	void waitingAtAcceptanceLooksRunning() throws Exception {
		UUID companyId = insertCompany();
		insertLeafWithCode("봉지라면-" + UUID.randomUUID());
		aiAccepts("WAITING");

		this.mvc
			.perform(as(post(IDEA_ANALYSES), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content("{\"oneLiner\":\"짜장 라면\"}"))
			.andExpect(status().isAccepted())
			.andExpect(jsonPath("$.status").value("RUNNING"));
	}

	@Test
	@DisplayName("ROC-118: 접수 응답 헤더의 requestId로 AI_JOB_ACCEPTED를 찾으면 응답과 같은 jobId와 내부 상태(WAITING)가 있고, 한 줄 소개·기업 ID는 없다")
	void acceptedLogLinksRequestIdToJobId(CapturedOutput output) throws Exception {
		UUID companyId = insertCompany();
		insertLeafWithCode("봉지라면-" + UUID.randomUUID());
		String aiJobId = aiAccepts("WAITING");

		MvcResult result = this.mvc
			.perform(as(post(IDEA_ANALYSES), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content("{\"oneLiner\":\"트러플 향 짜장 라면\"}"))
			.andExpect(status().isAccepted())
			.andExpect(jsonPath("$.jobId").value(aiJobId))
			.andReturn();

		String requestId = result.getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(this.ai.requests("POST", AI_SUBMIT).get(0).header(RequestIdFilter.HEADER)).isEqualTo(requestId);
		assertThat(output.getAll())
			.contains("AI_JOB_ACCEPTED jobId=" + aiJobId + " type=idea_analysis status=WAITING requestId=" + requestId);
		List<String> jobLines = output.getAll().lines().filter((line) -> line.contains("AI_JOB_")).toList();
		assertThat(jobLines).allSatisfy((line) -> assertThat(line).doesNotContain(companyId.toString())
			.doesNotContain("트러플"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "{}", "{\"oneLiner\":null}", "{\"oneLiner\":\"\"}", "{\"oneLiner\":\"   \\n \"}" })
	@DisplayName("ROC-195: 한 줄 소개가 없거나 공백뿐이면 400 ONE_LINER_REQUIRED이고 AI를 부르지 않는다")
	void oneLinerRequired(String body) throws Exception {
		this.mvc
			.perform(as(post(IDEA_ANALYSES), insertCompany(), AccountRole.COMPANY)
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("ONE_LINER_REQUIRED"))
			.andExpect(jsonPath("$.error.message").value("한 줄 소개를 입력해 주세요."));
		assertThat(this.ai.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-195: 본문이 없어도 400 ONE_LINER_REQUIRED다")
	void emptyBody() throws Exception {
		this.mvc.perform(as(post(IDEA_ANALYSES), insertCompany(), AccountRole.COMPANY))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("ONE_LINER_REQUIRED"));
		assertThat(this.ai.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-195: 앞뒤 공백을 지운 한 줄 소개가 200자를 넘으면 400 INVALID_INPUT(fields oneLiner)이고, 정확히 200자는 접수한다")
	void oneLinerLength() throws Exception {
		UUID companyId = insertCompany();
		insertLeafWithCode("봉지라면-" + UUID.randomUUID());

		this.mvc
			.perform(as(post(IDEA_ANALYSES), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(Map.of("oneLiner", "가".repeat(201)))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
			.andExpect(jsonPath("$.error.details.fields[0].field").value("oneLiner"));
		assertThat(this.ai.requests()).isEmpty();

		aiAccepts("CREATED");
		this.mvc
			.perform(as(post(IDEA_ANALYSES), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(Map.of("oneLiner", "  " + "가".repeat(200) + "  "))))
			.andExpect(status().isAccepted());
		assertThat(JSON.readTree(this.ai.requests().get(0).body()).get("oneLiner").stringValue()).hasSize(200);
	}

	@ParameterizedTest
	@EnumSource(value = AccountRole.class, names = { "CONSUMER", "OPERATOR" })
	@DisplayName("ROC-195: 소비자·운영자는 403 FORBIDDEN이고 AI를 부르지 않는다")
	void nonCompanyForbidden(AccountRole role) throws Exception {
		this.mvc
			.perform(as(post(IDEA_ANALYSES), UUID.randomUUID(), role).contentType(MediaType.APPLICATION_JSON)
				.content("{\"oneLiner\":\"짜장 라면\"}"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
		assertThat(this.ai.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-195: 비회원은 401 UNAUTHORIZED다")
	void anonymousUnauthorized() throws Exception {
		this.mvc
			.perform(post(IDEA_ANALYSES).contentType(MediaType.APPLICATION_JSON).content("{\"oneLiner\":\"짜장 라면\"}"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
		assertThat(this.ai.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-195: AI가 접수 본문을 400 INVALID_INPUT으로 거절하면 backend 요청 버그라 500 INTERNAL_ERROR(AI 원문 없음)이고, 503 AI_BUDGET_EXCEEDED는 그대로 전달한다")
	void aiErrors(CapturedOutput output) throws Exception {
		UUID companyId = insertCompany();
		insertLeafWithCode("봉지라면-" + UUID.randomUUID());
		String body = "{\"oneLiner\":\"짜장 라면\"}";

		this.ai.respond("POST", AI_SUBMIT, 400, "{\"error\":{\"code\":\"INVALID_INPUT\",\"message\":\"입력 값을 확인해 주세요.\","
				+ "\"details\":{\"fields\":[{\"field\":\"categories.0.naverCategoryCode\",\"reason\":\"Field required\"}]}}}");
		this.mvc
			.perform(as(post(IDEA_ANALYSES), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.error.code").value("INTERNAL_ERROR"))
			.andExpect(jsonPath("$.error.details.fields").doesNotExist());
		assertThat(output.getAll()).contains("AI rejected the idea analysis request as INVALID_INPUT");

		this.ai.respond("POST", AI_SUBMIT, 503,
				"{\"error\":{\"code\":\"AI_BUDGET_EXCEEDED\",\"message\":\"이번 달 AI 예산을 모두 썼습니다.\",\"details\":{}}}");
		this.mvc
			.perform(as(post(IDEA_ANALYSES), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.error.code").value("AI_BUDGET_EXCEEDED"));
		// 한 줄 소개는 로그에 남기지 않는다.
		assertThat(output.getAll()).doesNotContain("짜장 라면");
	}

	@Test
	@DisplayName("ROC-195: AI 작업 보관소가 진행 중 작업만으로 꽉 차면 AI를 부르지 않고 503 AI_UNAVAILABLE이다")
	void fullStoreRejectsBeforeCallingAi() throws Exception {
		UUID companyId = insertCompany();
		insertLeafWithCode("봉지라면-" + UUID.randomUUID());
		// 보관소는 공유 컨텍스트다. 보관 기간 뒤로 시계를 옮겨 다른 테스트의 작업을 모두 지운 뒤 진행 중 작업으로 채우고, 끝나면 다시 지운다.
		Instant filledAt = Instant.now().plus(Duration.ofDays(365));
		this.clock.fixAt(filledAt);
		try {
			int filled = 0;
			while (this.aiJobStore.hasRoom() && filled <= this.aiJobProperties.maxEntries()) {
				this.aiJobStore.add("filler-" + UUID.randomUUID(), "idea_analysis", companyId, "filler-" + filled,
						AiJobStatus.WAITING);
				filled++;
			}
			assertThat(this.aiJobStore.hasRoom()).isFalse();
			aiAccepts("CREATED");

			this.mvc
				.perform(as(post(IDEA_ANALYSES), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
					.content("{\"oneLiner\":\"짜장 라면\"}"))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.error.code").value("AI_UNAVAILABLE"))
				.andExpect(jsonPath("$.error.message").value(AiJobStore.CAPACITY_MESSAGE));
			assertThat(this.ai.requests()).isEmpty();
		}
		finally {
			this.clock.fixAt(filledAt.plus(this.aiJobProperties.ttl()));
			this.aiJobStore.size();
			this.clock.reset();
		}
	}

	@Test
	@DisplayName("ROC-195: 네이버 분야 코드가 있는 세부 카테고리가 하나도 없으면 설정 문제라 AI를 부르지 않고 503 AI_UNAVAILABLE(ERROR 로그)이다")
	void noCategoryWithCode(CapturedOutput output) throws Exception {
		UUID companyId = insertCompany();
		// 공유 DB의 다른 테스트 카테고리 코드를 잠시 지웠다가 되돌린다.
		List<Map<String, Object>> saved = this.jdbc.queryForList(
				"select id, \"naverCategoryCode\" as code from category where \"naverCategoryCode\" is not null");
		this.jdbc.update("update category set \"naverCategoryCode\" = null");
		try {
			aiAccepts("CREATED");
			this.mvc
				.perform(as(post(IDEA_ANALYSES), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
					.content("{\"oneLiner\":\"짜장 라면\"}"))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.error.code").value("AI_UNAVAILABLE"));
			assertThat(this.ai.requests()).isEmpty();
			assertThat(output.getAll()).contains("idea analysis has no leaf category with a naver category code");
		}
		finally {
			for (Map<String, Object> row : saved) {
				setNaverCode((Integer) row.get("id"), (String) row.get("code"));
			}
		}
	}

	@Test
	@DisplayName("ROC-195: 접수한 작업은 공통 작업 조회로 읽고, 다른 기업은 403 FORBIDDEN_COMPANY다")
	void acceptedJobIsOwnedByCompany() throws Exception {
		UUID companyId = insertCompany();
		insertLeafWithCode("봉지라면-" + UUID.randomUUID());
		String aiJobId = aiAccepts("CREATED");
		String jobId = submit(companyId, "짜장 라면");
		this.ai.respond("GET", "/ai/v1/jobs/" + aiJobId, 200,
				"{\"jobId\":\"" + aiJobId + "\",\"type\":\"idea_analysis\",\"status\":\"RUNNING\"}");

		this.mvc.perform(as(get(AI_JOBS + jobId),
				companyId, AccountRole.COMPANY))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.type").value("idea_analysis"))
			.andExpect(jsonPath("$.status").value("RUNNING"));
		this.mvc.perform(as(get(AI_JOBS + jobId),
				insertCompany(), AccountRole.COMPANY))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.error.code").value("FORBIDDEN_COMPANY"));
		assertThat(jobId).isEqualTo(aiJobId);
	}

}
