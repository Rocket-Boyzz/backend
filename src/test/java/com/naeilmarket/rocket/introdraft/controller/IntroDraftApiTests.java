package com.naeilmarket.rocket.introdraft.controller;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.ai.client.AiJobAccepted;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.aijob.persistence.AiJobStore;
import com.naeilmarket.rocket.aijob.service.AiJobService;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.web.RequestIdFilter;
import com.naeilmarket.rocket.support.FakeAiServer.RecordedRequest;
import com.naeilmarket.rocket.support.FakeAiServerApiTestSupport;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-196: 상품 설명 초안 생성 접수 {@code POST /api/v1/intro-drafts}(API 명세서 §6 [초안], 공통 ADR-013·033)를 가짜 AI 서버까지 거쳐
 * 확인한다. 입력 검사는 수정본 저장과 같은 규칙·코드이고, AI에는 카테고리 이름으로 바꾼 본문을 보낸 뒤 backend jobId로 202를 준다.
 */
class IntroDraftApiTests extends FakeAiServerApiTestSupport {

	private static final String INTRO_DRAFTS = "/api/v1/intro-drafts";

	private static final String AI_SUBMIT = "/ai/v1/intro-drafts";

	private static final String ACCEPTED = "{\"jobId\":\"ai-intro-1\",\"type\":\"intro_draft\",\"status\":\"CREATED\"}";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	/** {@code rocket.ai.job-max-entries} 기본값(application.properties). */
	private static final int DEFAULT_JOB_MAX_ENTRIES = 1000;

	@Autowired
	private AiJobService aiJobs;

	@Autowired
	private AiJobStore aiJobStore;

	@Test
	@DisplayName("ROC-196: 접수하면 202 { jobId(job_+20자), type, status, statusUrl }을 주고 AI에는 카테고리 이름·핵심 특징을 담아 같은 X-Request-Id로 보낸다")
	void acceptsAndForwardsToAi() throws Exception {
		UUID companyId = insertCompany();
		int leaf = insertCategoryTree("그래놀라-" + UUID.randomUUID(), "g")[2];
		String leafName = this.jdbc.queryForObject("select name from category where id = ?", String.class, leaf);
		AI.respond("POST", AI_SUBMIT, 202, ACCEPTED);

		Map<String, Object> body = validBody(leaf);
		body.put("name", "  바삭 그래놀라  ");
		body.put("unitLabel", " 300g ");
		body.put("keyFeatures", " 귀리 70% ");
		body.put("keywords", List.of(" 아침 ", "", "  ", "간식"));
		body.put("companyDescription", "예전 필드라 무시한다");

		MvcResult result = this.mvc
			.perform(as(post(INTRO_DRAFTS), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(body)))
			.andExpect(status().isAccepted())
			.andExpect(jsonPath("$.length()").value(4))
			.andExpect(jsonPath("$.type").value("intro_draft"))
			.andExpect(jsonPath("$.status").value("CREATED"))
			.andReturn();

		String jobId = JsonPath.read(result.getResponse().getContentAsString(), "$.jobId");
		assertThat(jobId).matches("job_[a-z0-9]{20}").isNotEqualTo("ai-intro-1");
		assertThat((String) JsonPath.read(result.getResponse().getContentAsString(), "$.statusUrl"))
			.isEqualTo("/api/v1/ai-jobs/" + jobId);

		List<RecordedRequest> requests = AI.requests();
		assertThat(requests).hasSize(1);
		RecordedRequest sent = requests.get(0);
		assertThat(sent.method()).isEqualTo("POST");
		assertThat(sent.path()).isEqualTo(AI_SUBMIT);
		assertThat(sent.header(RequestIdFilter.HEADER)).isEqualTo(result.getResponse().getHeader(RequestIdFilter.HEADER));
		JsonNode aiBody = JSON.readTree(sent.body());
		assertThat(fieldNames(aiBody)).containsExactly("name", "categoryName", "price", "unitLabel", "keyFeatures",
				"description", "keywords", "totalAmount", "amountUnit");
		assertThat(aiBody.get("name").stringValue()).isEqualTo("바삭 그래놀라");
		assertThat(aiBody.get("categoryName").stringValue()).isEqualTo(leafName);
		assertThat(aiBody.get("price").intValue()).isEqualTo(3000);
		assertThat(aiBody.get("unitLabel").stringValue()).isEqualTo("300g");
		assertThat(aiBody.get("keyFeatures").stringValue()).isEqualTo("귀리 70%");
		assertThat(aiBody.get("description").isNull()).isTrue();
		assertThat(aiBody.get("keywords").toString()).isEqualTo("[\"아침\",\"간식\"]");
		assertThat(aiBody.get("totalAmount").isNull()).isTrue();
		assertThat(aiBody.get("amountUnit").isNull()).isTrue();
		assertThat(sent.body()).doesNotContain("companyDescription").doesNotContain("categoryId");
	}

	@Test
	@DisplayName("ROC-196: 기업이 쓴 설명과 전체 중량이 있으면 AI에 description·totalAmount(뒤쪽 0 없이)·카테고리의 amountUnit을 함께 보낸다")
	void forwardsDescriptionAndTotalAmount() throws Exception {
		UUID companyId = insertCompany();
		int leaf = insertCategoryTree("아이스크림-" + UUID.randomUUID(), "ml")[2];
		AI.respond("POST", AI_SUBMIT, 202, ACCEPTED);

		Map<String, Object> body = validBody(leaf);
		body.put("description", "  직접 쓴 설명  ");
		this.mvc
			.perform(as(post(INTRO_DRAFTS), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(body).replace("}", ",\"totalAmount\":600.50}")))
			.andExpect(status().isAccepted());

		JsonNode aiBody = JSON.readTree(AI.requests().get(0).body());
		assertThat(aiBody.get("description").stringValue()).isEqualTo("직접 쓴 설명");
		assertThat(aiBody.get("totalAmount").toString()).isEqualTo("600.5");
		assertThat(aiBody.get("amountUnit").stringValue()).isEqualTo("ml");
	}

	@Test
	@DisplayName("ROC-196: 필수값이 빠지면 400 REQUIRED_FIELD_MISSING과 빠진 항목(name·categoryId·price·unitLabel·keyFeatures 순서)을 주고 AI를 부르지 않는다")
	void requiredFieldsMissing() throws Exception {
		UUID companyId = insertCompany();

		MvcResult result = this.mvc
			.perform(as(post(INTRO_DRAFTS), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"  \",\"categoryId\":null,\"unitLabel\":\"\",\"keyFeatures\":\" \"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("REQUIRED_FIELD_MISSING"))
			.andReturn();

		assertThat(fieldNames(result)).containsExactly("name", "categoryId", "price", "unitLabel", "keyFeatures");
		assertThat(fieldReasons(result)).containsExactly("상품명을 입력해 주세요.", "카테고리를 선택해 주세요.", "테스트 가격을 입력해 주세요.",
				"용량/구성을 입력해 주세요.", "핵심 특징을 입력해 주세요.");
		assertThat(AI.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-196: 본문이 없으면 모든 필수값이 빠진 것으로 본다")
	void emptyBody() throws Exception {
		MvcResult result = this.mvc.perform(as(post(INTRO_DRAFTS), insertCompany(), AccountRole.COMPANY))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("REQUIRED_FIELD_MISSING"))
			.andReturn();
		assertThat(fieldNames(result)).hasSize(5);
		assertThat(AI.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-196: 카테고리·가격이 정수가 아니고 전체 중량 형식이 틀리면 400 INVALID_INPUT과 틀린 항목을 모두 준다")
	void invalidNumbers() throws Exception {
		MvcResult result = this.mvc
			.perform(as(post(INTRO_DRAFTS), insertCompany(), AccountRole.COMPANY)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"그래놀라\",\"categoryId\":\"1\",\"price\":100.9,\"unitLabel\":\"300g\","
						+ "\"keyFeatures\":\"귀리\",\"totalAmount\":1.234}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
			.andReturn();
		assertThat(fieldNames(result)).containsExactly("categoryId", "price", "totalAmount");
		assertThat(AI.requests()).isEmpty();
	}

	@ParameterizedTest(name = "totalAmount {0}")
	@ValueSource(strings = { "0", "-1", "\"600\"", "100000000" })
	@DisplayName("ROC-196: 전체 중량이 있으면 수정본 저장과 같은 규칙으로 검사한다")
	void invalidTotalAmount(String totalAmount) throws Exception {
		int leaf = insertCategoryTree("과자-" + UUID.randomUUID(), "g")[2];
		String body = JSON.writeValueAsString(validBody(leaf)).replace("}", ",\"totalAmount\":" + totalAmount + "}");

		MvcResult result = this.mvc
			.perform(as(post(INTRO_DRAFTS), insertCompany(), AccountRole.COMPANY)
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
			.andReturn();
		assertThat(fieldNames(result)).containsExactly("totalAmount");
		assertThat(AI.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-196: 테스트 가격이 100원 미만이면 400 INVALID_TEST_PRICE다")
	void priceBelowMinimum() throws Exception {
		int leaf = insertCategoryTree("과자-" + UUID.randomUUID(), "g")[2];
		Map<String, Object> body = validBody(leaf);
		body.put("price", 99);

		this.mvc
			.perform(as(post(INTRO_DRAFTS), insertCompany(), AccountRole.COMPANY)
				.contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(body)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("INVALID_TEST_PRICE"));
		assertThat(AI.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-196: 정리한 키워드가 11개면 400 TOO_MANY_KEYWORDS, 빈 값을 빼고 10개면 접수한다")
	void tooManyKeywords() throws Exception {
		UUID companyId = insertCompany();
		int leaf = insertCategoryTree("과자-" + UUID.randomUUID(), "g")[2];
		Map<String, Object> body = validBody(leaf);
		body.put("keywords", keywords(11));
		this.mvc
			.perform(as(post(INTRO_DRAFTS), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(body)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("TOO_MANY_KEYWORDS"));
		assertThat(AI.requests()).isEmpty();

		List<String> tenWithBlanks = new ArrayList<>(keywords(10));
		tenWithBlanks.add(" ");
		tenWithBlanks.add("");
		body.put("keywords", tenWithBlanks);
		AI.respond("POST", AI_SUBMIT, 202, ACCEPTED);
		this.mvc
			.perform(as(post(INTRO_DRAFTS), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(body)))
			.andExpect(status().isAccepted());
	}

	@Test
	@DisplayName("ROC-196: 키워드 목록에 숫자가 섞이면(\"a\", 1) 수정본 저장과 같게 숫자를 문자열로 받아 AI에 보낸다")
	void keywordsWithNumber() throws Exception {
		int leaf = insertCategoryTree("과자-" + UUID.randomUUID(), "g")[2];
		Map<String, Object> body = validBody(leaf);
		body.put("keywords", List.of("a", 1));
		AI.respond("POST", AI_SUBMIT, 202, ACCEPTED);

		this.mvc
			.perform(as(post(INTRO_DRAFTS), insertCompany(), AccountRole.COMPANY)
				.contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(body)))
			.andExpect(status().isAccepted());
		assertThat(JSON.readTree(AI.requests().get(0).body()).get("keywords").toString())
			.isEqualTo("[\"a\",\"1\"]");
	}

	@Test
	@DisplayName("ROC-196: 없는 카테고리·세부가 아닌 카테고리는 400 INVALID_INPUT(fields categoryId)이고 AI를 부르지 않는다")
	void unusableCategory() throws Exception {
		UUID companyId = insertCompany();
		int[] tree = insertCategoryTree("과자-" + UUID.randomUUID(), "g");
		int missing = this.jdbc.queryForObject("select coalesce(max(id), 0) + 1000 from category", Integer.class);

		assertCategoryRejected(companyId, missing, "없는 카테고리입니다.");
		assertCategoryRejected(companyId, tree[1], "세부 카테고리를 선택해 주세요.");
		assertCategoryRejected(companyId, tree[0], "세부 카테고리를 선택해 주세요.");
		assertThat(AI.requests()).isEmpty();
	}

	@ParameterizedTest
	@EnumSource(value = AccountRole.class, names = { "CONSUMER", "OPERATOR" })
	@DisplayName("ROC-196: 소비자·운영자는 403 FORBIDDEN이고 AI를 부르지 않는다")
	void nonCompanyForbidden(AccountRole role) throws Exception {
		this.mvc
			.perform(as(post(INTRO_DRAFTS), UUID.randomUUID(), role).contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(validBody(1))))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
		assertThat(AI.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-196: 비회원은 401 UNAUTHORIZED다")
	void anonymousUnauthorized() throws Exception {
		this.mvc
			.perform(post(INTRO_DRAFTS).contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(validBody(1))))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
		assertThat(AI.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-196: AI가 접수에서 503 AI_BUDGET_EXCEEDED·AI_UNAVAILABLE을 주면 같은 상태·code로 전달한다")
	void forwardsAiErrors() throws Exception {
		UUID companyId = insertCompany();
		int leaf = insertCategoryTree("과자-" + UUID.randomUUID(), "g")[2];
		String body = JSON.writeValueAsString(validBody(leaf));

		AI.respond("POST", AI_SUBMIT, 503,
				"{\"error\":{\"code\":\"AI_BUDGET_EXCEEDED\",\"message\":\"이번 달 AI 예산을 모두 썼습니다.\",\"details\":{}}}");
		this.mvc
			.perform(as(post(INTRO_DRAFTS), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.error.code").value("AI_BUDGET_EXCEEDED"));

		AI.respond("POST", AI_SUBMIT, 503, "{\"error\":{\"code\":\"AI_UNAVAILABLE\",\"message\":\"LLM 오류\","
				+ "\"details\":{\"traceId\":\"run-9\",\"attempts\":3}}}");
		this.mvc
			.perform(as(post(INTRO_DRAFTS), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.error.code").value("AI_UNAVAILABLE"))
			.andExpect(jsonPath("$.error.details.traceId").value("run-9"));
	}

	@Test
	@DisplayName("ROC-196: AI 작업 저장소가 가득 차면 입력 검사 뒤 AI를 부르지 않고 429 TOO_MANY_REQUESTS다")
	void fullStoreRejectsBeforeCallingAi() throws Exception {
		UUID companyId = insertCompany();
		int leaf = insertCategoryTree("과자-" + UUID.randomUUID(), "g")[2];
		Instant filledAt = Instant.now();
		this.clock.fixAt(filledAt);
		// 채우는 도중에 실패해도 채운 작업이 공유 컨텍스트에 남지 않도록 시계를 멈춘 직후부터 finally로 정리한다.
		try {
			// 다른 테스트가 남긴 작업까지 세어 상한(기본 1000개)까지 채운다. AI 대신 바로 접수 응답을 준다.
			int filled = 0;
			BusinessException rejected = null;
			while (rejected == null && filled <= DEFAULT_JOB_MAX_ENTRIES) {
				try {
					this.aiJobs.create(companyId, "intro_draft",
							() -> new AiJobAccepted("filler", "intro_draft", AiJobStatus.CREATED));
					filled++;
				}
				catch (BusinessException ex) {
					rejected = ex;
				}
			}
			assertThat(rejected).isNotNull();
			assertThat(rejected.getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS);
			assertThat(filled).isLessThanOrEqualTo(DEFAULT_JOB_MAX_ENTRIES);
			AI.respond("POST", AI_SUBMIT, 202, ACCEPTED);

			this.mvc
				.perform(as(post(INTRO_DRAFTS), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
					.content(JSON.writeValueAsString(validBody(leaf))))
				.andExpect(status().isTooManyRequests())
				.andExpect(jsonPath("$.error.code").value("TOO_MANY_REQUESTS"));
			assertThat(AI.requests()).isEmpty();
		}
		finally {
			// 채운 작업이 다른 테스트에 남지 않게 보관 기간 뒤로 시계를 옮겨 지운다.
			this.clock.fixAt(filledAt.plus(Duration.ofHours(2)));
			this.aiJobStore.find("job_aaaaaaaaaaaaaaaaaaaa");
			this.clock.reset();
		}
	}

	private void assertCategoryRejected(UUID companyId, int categoryId, String reason) throws Exception {
		MvcResult result = this.mvc
			.perform(as(post(INTRO_DRAFTS), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(validBody(categoryId))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
			.andReturn();
		assertThat(fieldNames(result)).containsExactly("categoryId");
		assertThat(fieldReasons(result)).containsExactly(reason);
	}

	static Map<String, Object> validBody(int categoryId) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("name", "바삭 그래놀라");
		body.put("categoryId", categoryId);
		body.put("price", 3000);
		body.put("unitLabel", "300g");
		body.put("keyFeatures", "귀리 70%, 무설탕");
		return body;
	}

	private static List<String> keywords(int count) {
		List<String> keywords = new ArrayList<>();
		for (int i = 1; i <= count; i++) {
			keywords.add("키워드" + i);
		}
		return keywords;
	}

	private static List<String> fieldNames(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.propertyNames().forEach(names::add);
		return names;
	}

	private static List<String> fieldNames(MvcResult result) throws Exception {
		return JsonPath.read(result.getResponse().getContentAsString(), "$.error.details.fields[*].field");
	}

	private static List<String> fieldReasons(MvcResult result) throws Exception {
		return JsonPath.read(result.getResponse().getContentAsString(), "$.error.details.fields[*].reason");
	}

}
