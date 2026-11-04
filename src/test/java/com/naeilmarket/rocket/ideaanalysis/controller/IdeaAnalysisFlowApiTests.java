package com.naeilmarket.rocket.ideaanalysis.controller;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.web.RequestIdFilter;
import com.naeilmarket.rocket.ideaanalysis.service.IdeaAnalysisRecords;
import com.naeilmarket.rocket.ideaanalysis.service.IdeaAnalysisRecords.NaverStage;
import com.naeilmarket.rocket.support.FakeAiServer;
import com.naeilmarket.rocket.support.FakeNaverServer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-195: 1차 아이디어 분석의 조회 흐름. AI가 {@code WAITING}이 되면 작업 조회가 네이버 단계(데이터랩·검색광고 조회 → {@code naver-results}
 * 제출)를 스레드풀에 한 번 맡기고, 브라우저에는 {@code RUNNING}으로 보인다. 완료 결과에는 backend가 {@code oneLiner}·{@code priceStats}를
 * 붙인다. 시계는 2026-11-04(수, KST)에 고정해 조회 기간(2026-09-07 ~ 2026-11-01, 8주)과 검색광고 서명 시각을 정한다.
 */
class IdeaAnalysisFlowApiTests extends IdeaAnalysisApiTestSupport {

	private static final Instant NOW = Instant.parse("2026-11-04T03:00:00Z");

	private static final String ONE_LINER = "트러플 향을 더한 짜장 봉지라면";

	private static final String DATALAB_KEYWORDS = "/v1/datalab/shopping/category/keywords";

	private static final String DATALAB_GENDER = "/v1/datalab/shopping/category/keyword/gender";

	private static final String DATALAB_AGE = "/v1/datalab/shopping/category/keyword/age";

	private static final String KEYWORDS_TOOL = "/keywordstool";

	private static final String FOOD = "50000006";

	@Autowired
	private IdeaAnalysisRecords records;

	private UUID companyId;

	private int[] tree;

	private String leafName;

	private String leafCode;

	@BeforeEach
	void setUp() {
		this.clock.fixAt(NOW);
		this.companyId = insertCompany();
		this.leafName = "봉지라면-" + UUID.randomUUID();
		this.tree = insertLeafWithCode(this.leafName);
		this.leafCode = naverCode(this.tree[2]);
	}

	@Test
	@DisplayName("ROC-195: WAITING이면 브라우저에는 RUNNING(결과 없음)이고, 네이버를 조회해 #72 형식의 naver-results를 같은 requestId로 한 번 보낸다. 완료 결과에는 oneLiner·priceStats가 붙는다")
	void waitingRunsNaverStageAndCompletedResultIsEnriched() throws Exception {
		String jobId = acceptAndWait();
		stubNaver(jobId);

		MvcResult poll = this.mvc.perform(as(get(AI_JOBS + jobId), this.companyId, AccountRole.COMPANY))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("RUNNING"))
			.andExpect(jsonPath("$.result").doesNotExist())
			.andReturn();
		String requestId = poll.getResponse().getHeader(RequestIdFilter.HEADER);

		FakeAiServer.RecordedRequest submitted = await(() -> naverResults(jobId), 1).get(0);
		awaitStage(jobId, NaverStage.SUBMITTED);
		assertThat(submitted.header(RequestIdFilter.HEADER)).isEqualTo(requestId);
		assertThat(JSON.readTree(submitted.body())).isEqualTo(JSON.readTree(expectedNaverResults()));

		// 데이터랩: 식품 분야 요소 한 요청, 상품 종류가 아닌 요소만 성별·연령, 세부 카테고리 분야 합성어 한 요청
		List<FakeNaverServer.RecordedRequest> keywords = this.naver.requests("POST", DATALAB_KEYWORDS);
		assertThat(keywords).hasSize(2);
		assertThat(keywords.get(0).header("X-Naver-Client-Id")).isEqualTo("test-datalab-id");
		assertThat(keywords.get(0).header("X-Naver-Client-Secret")).isEqualTo("test-datalab-secret");
		assertThat(JSON.readTree(keywords.get(0).body())).isEqualTo(JSON.readTree("""
				{"startDate":"2026-09-07","endDate":"2026-11-01","timeUnit":"week","category":"50000006",
				 "keyword":[{"name":"트러플","param":["트러플"]},{"name":"짜장","param":["짜장"]},{"name":"봉지라면","param":["봉지라면"]}]}
				"""));
		assertThat(JSON.readTree(keywords.get(1).body())).isEqualTo(JSON.readTree("""
				{"startDate":"2026-09-07","endDate":"2026-11-01","timeUnit":"week","category":"%s",
				 "keyword":[{"name":"트러플봉지라면","param":["트러플봉지라면"]},{"name":"짜장라면","param":["짜장라면"]}]}
				""".formatted(this.leafCode)));
		assertThat(this.naver.requests("POST", DATALAB_GENDER)).extracting((request) -> keyword(request.body()))
			.containsExactly("트러플", "짜장");
		assertThat(this.naver.requests("POST", DATALAB_AGE)).extracting((request) -> keyword(request.body()))
			.containsExactly("트러플", "짜장");

		// 검색광고: (종류, 낱말) 6개를 힌트 5개씩, 고정 시각으로 서명
		List<FakeNaverServer.RecordedRequest> searchAd = this.naver.requests("GET", KEYWORDS_TOOL);
		assertThat(searchAd).extracting((request) -> request.queryParam("hintKeywords"))
			.containsExactly("트러플,짜장,봉지라면,트러플짜장,트러플봉지라면", "짜장라면");
		String timestamp = Long.toString(NOW.toEpochMilli());
		assertThat(searchAd.get(0).header("X-Timestamp")).isEqualTo(timestamp);
		assertThat(searchAd.get(0).header("X-API-KEY")).isEqualTo("test-searchad-api-key");
		assertThat(searchAd.get(0).header("X-Customer")).isEqualTo("1234567");
		assertThat(searchAd.get(0).header("X-Signature"))
			.isEqualTo(hmac("test-searchad-secret", timestamp + ".GET./keywordstool"));

		// 이미 보낸 작업(SUBMITTED)은 다시 조회돼도 단계를 시작하지 않는다. 시작하지 않으므로 기다릴 백그라운드 작업도 없다.
		this.mvc.perform(as(get(AI_JOBS + jobId), this.companyId, AccountRole.COMPANY))
			.andExpect(jsonPath("$.status").value("RUNNING"));
		assertThat(this.records.stage(jobId)).contains(NaverStage.SUBMITTED);
		assertThat(naverResults(jobId)).hasSize(1);
		assertThat(this.naver.requests("POST", DATALAB_KEYWORDS)).hasSize(2);

		// 완료: AI 결과 + backend가 붙인 oneLiner·priceStats(카테고리 가격 통계 API와 같은 모양)
		ObjectNode completed = (ObjectNode) JSON.readTree(phaseOne());
		completed.set("trend", JSON.readTree("{\"cards\":[],\"textSource\":\"template\"}"));
		this.ai.respond("GET", "/ai/v1/jobs/" + jobId, 200, "{\"jobId\":\"" + jobId
				+ "\",\"type\":\"idea_analysis\",\"status\":\"COMPLETED\",\"traceId\":\"trace-2\",\"result\":" + completed + "}");
		this.mvc.perform(as(get(AI_JOBS + jobId), this.companyId, AccountRole.COMPANY))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("COMPLETED"))
			.andExpect(jsonPath("$.result.oneLiner").value(ONE_LINER))
			.andExpect(jsonPath("$.result.category.id").value(this.tree[2]))
			.andExpect(jsonPath("$.result.trend.textSource").value("template"))
			.andExpect(jsonPath("$.result.priceStats.categoryId").value(this.tree[2]))
			.andExpect(jsonPath("$.result.priceStats.status").value("insufficient"))
			.andExpect(jsonPath("$.result.priceStats.sampleCount").value(0))
			.andExpect(jsonPath("$.result.priceStats.medianPrice").isEmpty())
			.andExpect(jsonPath("$.result.priceStats.amountUnit").value("g"))
			.andExpect(jsonPath("$.result.priceStats.computedAt").isString());
		int aiCalls = this.ai.requests("GET", "/ai/v1/jobs/" + jobId).size();
		this.mvc.perform(as(get(AI_JOBS + jobId), this.companyId, AccountRole.COMPANY))
			.andExpect(jsonPath("$.result.oneLiner").value(ONE_LINER));
		assertThat(this.ai.requests("GET", "/ai/v1/jobs/" + jobId)).hasSize(aiCalls);
	}

	@Test
	@DisplayName("ROC-195: 같은 WAITING 작업을 동시에 6번 조회해도 네이버 조회와 naver-results 제출은 한 번뿐이다")
	void concurrentPollsStartNaverStageOnce() throws Exception {
		String jobId = acceptAndWait();
		// 요소 조회를 늦춰 단계가 진행 중일 때 다른 조회가 들어오게 한다.
		this.naver.respondAfter("POST", DATALAB_KEYWORDS, 200, elementsResponse(), 500);
		this.naver.respond("GET", KEYWORDS_TOOL, 200, "{\"keywordList\":[]}");
		this.naver.respond("POST", DATALAB_GENDER, 200, "{\"results\":[]}");
		this.naver.respond("POST", DATALAB_AGE, 200, "{\"results\":[]}");
		this.ai.respond("POST", naverResultsPath(jobId), 202,
				"{\"jobId\":\"" + jobId + "\",\"type\":\"idea_analysis\",\"status\":\"RUNNING\"}");

		ExecutorService pool = Executors.newFixedThreadPool(6);
		try {
			CountDownLatch start = new CountDownLatch(1);
			List<Future<Integer>> polls = new ArrayList<>();
			for (int i = 0; i < 6; i++) {
				polls.add(pool.submit(() -> {
					start.await();
					return this.mvc.perform(as(get(AI_JOBS + jobId), this.companyId, AccountRole.COMPANY))
						.andReturn()
						.getResponse()
						.getStatus();
				}));
			}
			start.countDown();
			for (Future<Integer> poll : polls) {
				assertThat(poll.get(10, TimeUnit.SECONDS)).isEqualTo(200);
			}
		}
		finally {
			pool.shutdownNow();
		}

		await(() -> naverResults(jobId), 1);
		awaitStage(jobId, NaverStage.SUBMITTED);
		assertThat(naverResults(jobId)).hasSize(1);
		// 요소 한 요청 + 합성어 한 요청
		assertThat(this.naver.requests("POST", DATALAB_KEYWORDS)).hasSize(2);
	}

	@Test
	@DisplayName("ROC-195: 네이버가 모두 실패해도 작업을 멈추지 않고 항목별 failed(HTTP_ERROR·RATE_LIMITED)로 보낸다. 실패한 요소는 성별·연령을 조회하지 않는다")
	void naverFailuresBecomeFailedItems() throws Exception {
		String jobId = acceptAndWait();
		this.naver.respondWhenBodyContains("POST", DATALAB_KEYWORDS, "\"" + FOOD + "\"", 500, "{}");
		this.naver.respondWhenBodyContains("POST", DATALAB_KEYWORDS, "\"" + this.leafCode + "\"", 429,
				"{\"errorCode\":\"010\"}");
		this.naver.respond("GET", KEYWORDS_TOOL, 401, "{}");
		this.ai.respond("POST", naverResultsPath(jobId), 202,
				"{\"jobId\":\"" + jobId + "\",\"type\":\"idea_analysis\",\"status\":\"RUNNING\"}");

		this.mvc.perform(as(get(AI_JOBS + jobId), this.companyId, AccountRole.COMPANY))
			.andExpect(jsonPath("$.status").value("RUNNING"));

		JsonNode body = JSON.readTree(await(() -> naverResults(jobId), 1).get(0).body());
		awaitStage(jobId, NaverStage.SUBMITTED);
		for (JsonNode item : body.get("groups").get(0).get("items")) {
			assertThat(item.get("status").stringValue()).isEqualTo("failed");
			assertThat(item.get("errorCode").stringValue()).isEqualTo("HTTP_ERROR");
			assertThat(item.get("weekly").isEmpty()).isTrue();
			assertThat(item.get("gender").isEmpty()).isTrue();
		}
		for (JsonNode item : body.get("groups").get(1).get("items")) {
			assertThat(item.get("status").stringValue()).isEqualTo("failed");
			assertThat(item.get("errorCode").stringValue()).isEqualTo("RATE_LIMITED");
		}
		assertThat(body.get("searchVolume")).hasSize(6)
			.allSatisfy((volume) -> {
				assertThat(volume.get("status").stringValue()).isEqualTo("failed");
				assertThat(volume.has("monthlyPc")).isFalse();
			});
		assertThat(this.naver.requests("POST", DATALAB_GENDER)).isEmpty();
		assertThat(this.naver.requests("POST", DATALAB_AGE)).isEmpty();
	}

	@Test
	@DisplayName("ROC-195: naver-results 제출이 AI 연결 실패로 끝나면 다음 조회 때 네이버를 다시 부르지 않고 같은 본문을 다시 보낸다")
	void failedSubmissionIsResentWithoutCallingNaverAgain() throws Exception {
		String jobId = acceptAndWait();
		stubNaver(jobId);
		this.ai.dropConnection("POST", naverResultsPath(jobId));

		this.mvc.perform(as(get(AI_JOBS + jobId), this.companyId, AccountRole.COMPANY))
			.andExpect(jsonPath("$.status").value("RUNNING"));
		String firstBody = await(() -> naverResults(jobId), 1).get(0).body();
		awaitStage(jobId, NaverStage.NOT_STARTED);
		int datalabCalls = this.naver.requests().size();
		this.ai.respond("POST", naverResultsPath(jobId), 202,
				"{\"jobId\":\"" + jobId + "\",\"type\":\"idea_analysis\",\"status\":\"RUNNING\"}");

		// 첫 실패 뒤 4초 전의 조회는 아무것도 하지 않는다(시작하지 않으므로 기다릴 백그라운드 작업이 없다).
		this.clock.fixAt(NOW.plusSeconds(3));
		this.mvc.perform(as(get(AI_JOBS + jobId), this.companyId, AccountRole.COMPANY))
			.andExpect(jsonPath("$.status").value("RUNNING"));
		assertThat(this.records.stage(jobId)).contains(NaverStage.NOT_STARTED);
		assertThat(naverResults(jobId)).hasSize(1);

		this.clock.fixAt(NOW.plusSeconds(4));
		this.mvc.perform(as(get(AI_JOBS + jobId), this.companyId, AccountRole.COMPANY))
			.andExpect(jsonPath("$.status").value("RUNNING"));

		List<FakeAiServer.RecordedRequest> sent = await(() -> naverResults(jobId), 2);
		awaitStage(jobId, NaverStage.SUBMITTED);
		assertThat(sent.get(1).body()).isEqualTo(firstBody);
		assertThat(this.naver.requests()).hasSize(datalabCalls);
	}

	@Test
	@DisplayName("ROC-195: AI가 409 JOB_NOT_WAITING을 주면 이미 받은 것으로 보고 다시 보내지 않는다")
	void jobNotWaitingCountsAsSubmitted() throws Exception {
		String jobId = acceptAndWait();
		stubNaver(jobId);
		this.ai.respond("POST", naverResultsPath(jobId), 409,
				"{\"error\":{\"code\":\"JOB_NOT_WAITING\",\"message\":\"x\",\"details\":{\"status\":\"RUNNING\"}}}");

		this.mvc.perform(as(get(AI_JOBS + jobId), this.companyId, AccountRole.COMPANY))
			.andExpect(jsonPath("$.status").value("RUNNING"));
		await(() -> naverResults(jobId), 1);
		awaitStage(jobId, NaverStage.SUBMITTED);
		int naverCalls = this.naver.requests().size();

		this.mvc.perform(as(get(AI_JOBS + jobId), this.companyId, AccountRole.COMPANY))
			.andExpect(jsonPath("$.status").value("RUNNING"));
		assertThat(this.records.stage(jobId)).contains(NaverStage.SUBMITTED);
		assertThat(naverResults(jobId)).hasSize(1);
		assertThat(this.naver.requests()).hasSize(naverCalls);
	}

	@Test
	@DisplayName("ROC-195: 요소가 없어 WAITING 없이 끝난 결과에도 oneLiner를 붙이고, 분류된 카테고리가 세부 카테고리가 아니면 priceStats는 null이다")
	void completedWithoutWaiting() throws Exception {
		String aiJobId = aiAccepts("CREATED");
		String jobId = submit(this.companyId, ONE_LINER);
		this.ai.respond("GET", "/ai/v1/jobs/" + jobId, 200, "{\"jobId\":\"" + aiJobId
				+ "\",\"type\":\"idea_analysis\",\"status\":\"COMPLETED\",\"result\":{\"category\":{\"id\":" + this.tree[1]
				+ ",\"path\":[\"a\",\"b\"],\"naverCategoryCode\":\"1\",\"confidence\":0.5,\"needsConfirmation\":true},"
				+ "\"elements\":[],\"elementSource\":\"fallback\",\"keywords\":[],\"combinations\":[],\"attempts\":3}}");

		this.mvc.perform(as(get(AI_JOBS + jobId), this.companyId, AccountRole.COMPANY))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("COMPLETED"))
			.andExpect(jsonPath("$.result.oneLiner").value(ONE_LINER))
			.andExpect(jsonPath("$.result.elements").isEmpty())
			.andExpect(jsonPath("$.result.priceStats").isEmpty());
		assertThat(this.naver.requests()).isEmpty();
	}

	/** 접수하고 AI 작업 조회가 WAITING(1차 결과)을 주게 한다. */
	private String acceptAndWait() throws Exception {
		aiAccepts("CREATED");
		String jobId = submit(this.companyId, ONE_LINER);
		this.ai.respond("GET", "/ai/v1/jobs/" + jobId, 200, "{\"jobId\":\"" + jobId
				+ "\",\"type\":\"idea_analysis\",\"status\":\"WAITING\",\"traceId\":\"trace-1\",\"result\":" + phaseOne()
				+ ",\"expiresAt\":\"2026-11-04T03:30:00+00:00\"}");
		return jobId;
	}

	/** ai#72 wait_naver가 내는 1차 결과 모양. 짜장은 상품 종류가 둘이라 봉지라면 후보를 골라야 한다. */
	private String phaseOne() {
		return """
				{"category":{"id":%d,"path":["%s","%s","%s"],"naverCategoryCode":"%s","confidence":0.91,"needsConfirmation":false},
				 "elements":[
				  {"term":"트러플","type":"ingredient","fromWord":"트러플","alternatives":["송로버섯"],
				   "compoundCandidates":[{"product":"봉지라면","terms":["트러플봉지라면","트러플라면"]}]},
				  {"term":"짜장","type":"ingredient","fromWord":"짜장","alternatives":[],
				   "compoundCandidates":[{"product":"컵라면","terms":["짜장컵라면"]},{"product":"봉지라면","terms":["짜장라면","짜장봉지라면"]}]},
				  {"term":"봉지라면","type":"product","fromWord":"봉지라면","alternatives":["라면"],"compoundCandidates":[]}],
				 "elementSource":"llm","keywords":["트러플","짜장","봉지라면"],"combinations":["트러플짜장"],"attempts":1}
				""".formatted(this.tree[2], categoryName(this.tree[0]), categoryName(this.tree[1]), this.leafName,
				this.leafCode);
	}

	/** 네이버 응답과 AI의 naver-results 202를 정한다. */
	private void stubNaver(String jobId) {
		this.naver.respondWhenBodyContains("POST", DATALAB_KEYWORDS, "\"" + FOOD + "\"", 200, elementsResponse());
		this.naver.respondWhenBodyContains("POST", DATALAB_KEYWORDS, "\"" + this.leafCode + "\"", 200, """
				{"results":[{"title":"트러플봉지라면","keyword":["트러플봉지라면"],"data":[{"period":"2026-10-05","ratio":1.2}]},
				 {"title":"짜장라면","keyword":["짜장라면"],"data":[]}]}
				""");
		this.naver.respondWhenBodyContains("POST", DATALAB_GENDER, "\"keyword\":\"트러플\"", 200, """
				{"results":[{"title":"트러플","data":[{"period":"2026-09-07","group":"f","ratio":31.81818},{"period":"2026-09-07","group":"m","ratio":92.20779}]}]}
				""");
		this.naver.respondWhenBodyContains("POST", DATALAB_GENDER, "\"keyword\":\"짜장\"", 200, """
				{"results":[{"title":"짜장","data":[{"period":"2026-09-07","group":"m","ratio":53.3}]}]}
				""");
		this.naver.respondWhenBodyContains("POST", DATALAB_AGE, "\"keyword\":\"트러플\"", 200, """
				{"results":[{"title":"트러플","data":[{"period":"2026-09-07","group":"30","ratio":98.66666}]}]}
				""");
		this.naver.respondWhenBodyContains("POST", DATALAB_AGE, "\"keyword\":\"짜장\"", 200, """
				{"results":[{"title":"짜장","data":[{"period":"2026-09-07","group":"50","ratio":68.75}]}]}
				""");
		this.naver.respond("GET", KEYWORDS_TOOL, 200, """
				{"keywordList":[{"relKeyword":"트러플","monthlyPcQcCnt":2190,"monthlyMobileQcCnt":25400},
				 {"relKeyword":"짜장","monthlyPcQcCnt":660,"monthlyMobileQcCnt":5290},
				 {"relKeyword":"봉지라면","monthlyPcQcCnt":860,"monthlyMobileQcCnt":1790},
				 {"relKeyword":"트러플 짜장","monthlyPcQcCnt":30,"monthlyMobileQcCnt":150},
				 {"relKeyword":"트러플봉지라면","monthlyPcQcCnt":"< 10","monthlyMobileQcCnt":"< 10"},
				 {"relKeyword":"라면","monthlyPcQcCnt":99999,"monthlyMobileQcCnt":99999}]}
				""");
		this.ai.respond("POST", naverResultsPath(jobId), 202,
				"{\"jobId\":\"" + jobId + "\",\"type\":\"idea_analysis\",\"status\":\"RUNNING\"}");
	}

	private static String elementsResponse() {
		return """
				{"startDate":"2026-09-07","endDate":"2026-11-01","timeUnit":"week","results":[
				 {"title":"트러플","keyword":["트러플"],"data":[{"period":"2026-09-07","ratio":73.19587},{"period":"2026-09-14","ratio":100}]},
				 {"title":"짜장","keyword":["짜장"],"data":[{"period":"2026-09-07","ratio":9.27835}]},
				 {"title":"봉지라면","keyword":["봉지라면"],"data":[]}]}
				""";
	}

	private String expectedNaverResults() {
		return """
				{"period":{"startDate":"2026-09-07","endDate":"2026-11-01","timeUnit":"week"},
				 "groups":[
				  {"scope":"elements","categoryName":"식품","items":[
				   {"term":"트러플","queriedTerm":"트러플","type":"ingredient","status":"ok",
				    "weekly":[{"period":"2026-09-07","ratio":73.19587},{"period":"2026-09-14","ratio":100}],
				    "gender":[{"period":"2026-09-07","group":"f","ratio":31.81818},{"period":"2026-09-07","group":"m","ratio":92.20779}],
				    "age":[{"period":"2026-09-07","group":"30","ratio":98.66666}]},
				   {"term":"짜장","queriedTerm":"짜장","type":"ingredient","status":"ok",
				    "weekly":[{"period":"2026-09-07","ratio":9.27835}],
				    "gender":[{"period":"2026-09-07","group":"m","ratio":53.3}],
				    "age":[{"period":"2026-09-07","group":"50","ratio":68.75}]},
				   {"term":"봉지라면","queriedTerm":"봉지라면","type":"product","status":"no_data","weekly":[],"gender":[],"age":[]}]},
				  {"scope":"compound","categoryName":"%s","productTerm":"봉지라면","items":[
				   {"term":"트러플","queriedTerm":"트러플봉지라면","type":"ingredient","status":"ok","tried":["트러플봉지라면"],
				    "weekly":[{"period":"2026-10-05","ratio":1.2}]},
				   {"term":"짜장","queriedTerm":"짜장라면","type":"ingredient","status":"no_data","tried":["짜장라면"],"weekly":[]}]}],
				 "searchVolume":[
				  {"term":"트러플","kind":"element","status":"ok","monthlyPc":2190,"monthlyMobile":25400},
				  {"term":"짜장","kind":"element","status":"ok","monthlyPc":660,"monthlyMobile":5290},
				  {"term":"봉지라면","kind":"element","status":"ok","monthlyPc":860,"monthlyMobile":1790},
				  {"term":"트러플짜장","kind":"combination","status":"ok","monthlyPc":30,"monthlyMobile":150},
				  {"term":"트러플봉지라면","kind":"compound","status":"ok","monthlyPc":"< 10","monthlyMobile":"< 10"},
				  {"term":"짜장라면","kind":"compound","status":"no_data"}]}
				""".formatted(this.leafName);
	}

	/** 네이버 단계가 이 단계가 될 때까지 기다린다(백그라운드 작업이 끝났다는 뜻). 5초 안에 안 되면 실패다. */
	private void awaitStage(String jobId, NaverStage expected) throws InterruptedException {
		long deadline = System.nanoTime() + 5_000_000_000L;
		while (!this.records.stage(jobId).equals(Optional.of(expected)) && System.nanoTime() < deadline) {
			Thread.sleep(10);
		}
		assertThat(this.records.stage(jobId)).contains(expected);
	}

	private List<FakeAiServer.RecordedRequest> naverResults(String jobId) {
		return this.ai.requests("POST", naverResultsPath(jobId));
	}

	private static String naverResultsPath(String jobId) {
		return AI_SUBMIT + "/" + jobId + "/naver-results";
	}

	private static String keyword(String body) {
		return JSON.readTree(body).get("keyword").stringValue();
	}

	private static String hmac(String key, String message) throws Exception {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		return Base64.getEncoder().encodeToString(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
	}

}
