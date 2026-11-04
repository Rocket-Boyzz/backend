package com.naeilmarket.rocket.bdd;

import java.lang.reflect.RecordComponent;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.cucumber.java.Before;
import io.cucumber.java.ParameterType;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.common.error.ErrorResponse;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.dashboard.MetricsTestData;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse;
import com.naeilmarket.rocket.support.FakeAiServer;
import com.naeilmarket.rocket.support.MutableClock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 권한 분리(features/auth.feature) 문장의 연결 코드. 기업 계정 로그인 문장은 다른 영역(진열 요청의 기업 K)도 함께 쓴다.
 *
 * <ul>
 * <li>기업(A·B·K)·상품(A1·B1) 이름은 시나리오 안에서만 쓰는 별칭이다. 행은 시나리오마다 {@link MetricsTestData}로 새로 넣는다.</li>
 * <li>"로그인해 있고"는 그 기업의 액세스 토큰을 만들어 둔다. 앞 문장이 준비하지 않은 기업이면 그 기업을 새로 만든다(진열 요청 배경의 기업 K).</li>
 * <li>"대시보드"는 지표 API {@code GET /company/products/{productId}/metrics}다(ROC-134). 응답은 {@link ResponseSteps}에 맡겨 상태
 * 코드·오류 코드 문장이 본다.</li>
 * <li>상품은 하루 전(지금 시계 기준)에 진열된 것으로 넣는다. 운영 기간(진열일 ~ 오늘)이 비지 않게 하려는 것이다.</li>
 * <li>역할 문장(TC-AUTH-006)의 "기업 대시보드 조회"는 지표 API, "운영자 요청 목록 조회"는 {@code GET /operator/product-reviews}다(API
 * 명세서 §7·§10). 기업이면 feature 메모대로 자사 상품으로, 소비자·운영자면 새 기업의 진열 상품으로 요청해 없는 상품이 아니라 역할 때문에
 * 거부되는지 본다.</li>
 * <li>"AI 인사이트"는 접수 API {@code POST /company/products/{productId}/insights}, "작업"은 작업 조회 API
 * {@code GET /ai-jobs/{jobId}}다(ROC-186, TC-AUTH-009). AI 서버는 가짜 서버({@link FakeAiServer})이고 시나리오마다 비운다. 작업 J1은
 * 기업 B가 접수해 만든 것이고, AI가 이미 끝낸 결과를 줄 수 있게 해 두어 권한 확인이 빠지면 결과가 새는지 볼 수 있게 한다.</li>
 * </ul>
 */
public class AuthSteps {

	private static final String COMPANY_PRODUCTS = "/api/v1/company/products";

	private static final String OPERATOR_PRODUCT_REVIEWS = "/api/v1/operator/product-reviews";

	private static final Duration LISTED_BEFORE_NOW = Duration.ofDays(1);

	private static final String AI_INSIGHTS_PATH = "/ai/v1/insights";

	/** 기업 B의 작업 J1을 AI가 끝낸 것으로 보이게 할 결과 문구. 작업 조회 거부 응답에 이 내용이 없어야 한다. */
	private static final String AI_RESULT_MARKER = "다른 기업에 보이면 안 되는 분석 결과";

	/** 공통 오류 형식의 최상위 키({@link ErrorResponse}의 필드, 지금은 {@code error} 하나). 거부 응답의 최상위 키는 정확히 이것뿐이어야 한다. */
	private static final List<String> ERROR_KEYS = componentNames(ErrorResponse.class);

	/**
	 * 지표 응답의 최상위 키({@link ProductMetricsResponse}의 필드: productId·range·collection·core·conversionRate·trend·segments).
	 * 거부 응답에는 어느 깊이에도 하나도 없어야 한다.
	 */
	private static final List<String> METRICS_KEYS = componentNames(ProductMetricsResponse.class);

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private MutableClock clock;

	@Autowired
	private ResponseSteps response;

	@Autowired
	private FakeAiServer ai;

	private final Map<String, UUID> companies = new HashMap<>();

	private final Map<String, TestProduct> products = new HashMap<>();

	private final Map<String, String> companyTokens = new HashMap<>();

	/** 작업 별칭(J1 등) → AI 서버가 만든 작업 ID. */
	private final Map<String, String> jobs = new HashMap<>();

	private UUID loggedInAccountId;

	private AccountRole loggedInRole;

	private String loggedInToken;

	/** 가짜 AI 서버는 JVM 하나를 모든 시나리오가 함께 쓰므로 시나리오마다 정해 둔 응답과 받은 요청을 비운다. */
	@Before
	public void resetFakeAiServer() {
		this.ai.reset();
	}

	/** 문장의 계정 유형. 다른 낱말은 문장에 맞지 않는다. */
	@ParameterType("소비자|기업|운영자")
	public AccountRole accountRole(String word) {
		return switch (word) {
			case "소비자" -> AccountRole.CONSUMER;
			case "기업" -> AccountRole.COMPANY;
			default -> AccountRole.OPERATOR;
		};
	}

	/** 문장의 API 이름. 다른 이름은 문장에 맞지 않는다. */
	@ParameterType("기업 대시보드 조회|운영자 요청 목록 조회")
	public ApiFeature apiFeature(String name) {
		return "기업 대시보드 조회".equals(name) ? ApiFeature.COMPANY_DASHBOARD : ApiFeature.OPERATOR_REVIEW_LIST;
	}

	/** 별칭 없는 계정. 그 역할의 계정을 새로 만들고 그 계정으로 로그인한다. */
	@Given("{accountRole} 계정으로 로그인해 있고")
	public void loggedInAs(AccountRole role) {
		UUID id = switch (role) {
			case CONSUMER -> data().insertConsumer();
			case COMPANY -> data().insertCompany();
			case OPERATOR -> insertOperator();
		};
		logIn(id, role, this.tokens.issueAccessToken(id, role));
	}

	@When("{apiFeature} API를 요청하면")
	public void requestApi(ApiFeature feature) throws Exception {
		String path = switch (feature) {
			case COMPANY_DASHBOARD -> metricsPath(dashboardProductForLoggedInAccount());
			case OPERATOR_REVIEW_LIST -> OPERATOR_PRODUCT_REVIEWS;
		};
		this.response.remember(this.mvc
			.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + loggedInToken()))
			.andReturn());
	}

	/** 두 기업을 새로 만들고, 그중 한 기업의 진열된 상품을 넣는다. 소유 기업이 두 기업 중 하나가 아니면 문장끼리 맞지 않아 실패한다. */
	@Given("기업 {word}와 기업 {word}가 있고 상품 {word}은 기업 {word}의 상품이다")
	public void companiesAndProduct(String first, String second, String product, String owner) {
		assertThat(first).as("서로 다른 두 기업").isNotEqualTo(second);
		assertThat(owner).as("상품 " + product + "의 소유 기업").isIn(first, second);
		MetricsTestData data = data();
		this.companies.computeIfAbsent(first, (alias) -> data.insertCompany());
		this.companies.computeIfAbsent(second, (alias) -> data.insertCompany());
		assertThat(this.products).as("앞 문장에 나온 상품").doesNotContainKey(product);
		this.products.put(product,
				data.insertListedProduct(companyId(owner), this.clock.instant().minus(LISTED_BEFORE_NOW)));
	}

	@Given("기업 {word} 계정으로 로그인해 있고")
	public void companyLoggedIn(String company) {
		UUID id = this.companies.computeIfAbsent(company, (alias) -> data().insertCompany());
		String token = this.tokens.issueAccessToken(id, AccountRole.COMPANY);
		this.companyTokens.put(company, token);
		logIn(id, AccountRole.COMPANY, token);
	}

	@When("상품 {word}의 대시보드를 요청하면")
	public void requestDashboard(String product) throws Exception {
		TestProduct target = product(product);
		this.response.remember(this.mvc
			.perform(get(metricsPath(target)).header(HttpHeaders.AUTHORIZATION, "Bearer " + loggedInToken()))
			.andReturn());
	}

	/** 로그인한 계정으로 그 상품의 AI 인사이트를 요청한다(기간은 생략, 운영 기간). AI 서버는 접수하겠다고 답하게 해 둔다. */
	@When("상품 {word}의 AI 인사이트를 요청하면")
	public void requestInsight(String product) throws Exception {
		TestProduct target = product(product);
		aiAcceptsNewJob();
		this.response.remember(this.mvc
			.perform(post(insightPath(target)).header(HttpHeaders.AUTHORIZATION, "Bearer " + loggedInToken()))
			.andReturn());
	}

	@Then("AI 서버에 인사이트 요청이 가지 않는다")
	public void noInsightRequestReachedAi() {
		assertThat(this.ai.requests("POST", AI_INSIGHTS_PATH)).as("AI 서버가 받은 인사이트 요청").isEmpty();
	}

	/**
	 * 그 기업이 그 상품의 인사이트를 접수해 작업이 만들어진 상태를 준비한다. 앞 문장이 준비하지 않은 기업·상품이면 새로 만든다(상품은 조회자가
	 * 있는 진열 상품). 요청한 기업의 로그인 상태는 바꾸지 않는다. AI 서버는 이 작업을 이미 끝낸 것으로 답하게 해 둔다.
	 */
	@Given("기업 {word}가 상품 {word}의 AI 인사이트를 요청해 작업 {word}이 만들어졌고")
	public void companyRequestedInsight(String company, String product, String job) throws Exception {
		MetricsTestData data = data();
		UUID companyId = this.companies.computeIfAbsent(company, (alias) -> data.insertCompany());
		if (!this.products.containsKey(product)) {
			TestProduct listed = data.insertListedProduct(companyId, this.clock.instant().minus(LISTED_BEFORE_NOW));
			data.view(listed, data.insertConsumer(), this.clock.instant().minus(Duration.ofHours(1)));
			this.products.put(product, listed);
		}
		String jobId = aiAcceptsNewJob();
		String token = this.tokens.issueAccessToken(companyId, AccountRole.COMPANY);
		this.response.remember(this.mvc
			.perform(post(insightPath(product(product))).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
			.andReturn());
		assertThat(this.response.last().getResponse().getStatus()).as(this.response.lastBody()).isEqualTo(202);
		this.ai.respond("GET", "/ai/v1/jobs/" + jobId, 200,
				"{\"jobId\":\"" + jobId + "\",\"type\":\"insight\",\"status\":\"COMPLETED\",\"traceId\":\"run-1\","
						+ "\"result\":{\"insight\":{\"summary\":\"" + AI_RESULT_MARKER + "\"}}}");
		this.jobs.put(job, jobId);
	}

	@When("작업 {word}의 상태를 조회하면")
	public void requestJob(String job) throws Exception {
		this.response.remember(this.mvc
			.perform(
					get("/api/v1/ai-jobs/" + jobId(job)).header(HttpHeaders.AUTHORIZATION, "Bearer " + loggedInToken()))
			.andReturn());
	}

	/** 거부 응답이 공통 오류 형식뿐인지, 작업의 결과·상태·ID가 어디에도 없는지 본다. */
	@Then("응답에 작업 {word}의 결과가 없다")
	public void noResultOf(String job) throws Exception {
		String jobId = jobId(job);
		String body = this.response.lastBody();
		Object json = JsonPath.parse(body).json();
		assertThat(json).as("응답 본문: " + body).isInstanceOf(Map.class);
		List<String> topLevelKeys = ((Map<?, ?>) json).keySet().stream().map(String::valueOf).toList();
		assertThat(topLevelKeys).as("응답 최상위 키: " + body).containsExactlyInAnyOrderElementsOf(ERROR_KEYS);
		List<String> keys = new ArrayList<>();
		collectKeys(json, keys);
		assertThat(keys).as("응답 키: " + body).doesNotContain("result", "status", "jobId", "traceId");
		assertThat(body).doesNotContain(jobId).doesNotContain(AI_RESULT_MARKER);
	}

	/**
	 * 세 가지를 본다. 응답의 최상위 키가 정확히 공통 오류 형식의 키({@link #ERROR_KEYS})인지, 응답 JSON의 모든 깊이의 키에 지표 응답의 키
	 * ({@link #METRICS_KEYS})가 하나도 없는지, 본문 어디에도 그 상품의 ID와 상품명이 없는지. 상품 ID는 uuid라 다른 값(requestId 등)에 우연히
	 * 들어갈 일이 없어 본문 글자로 찾는다.
	 */
	@Then("응답에 상품 {word}의 지표가 없다")
	public void noMetricsOf(String product) throws Exception {
		TestProduct target = product(product);
		String body = this.response.lastBody();
		Object json = JsonPath.parse(body).json();
		assertThat(json).as("응답 본문: " + body).isInstanceOf(Map.class);
		List<String> topLevelKeys = ((Map<?, ?>) json).keySet().stream().map(String::valueOf).toList();
		assertThat(topLevelKeys).as("응답 최상위 키: " + body).containsExactlyInAnyOrderElementsOf(ERROR_KEYS);
		List<String> keys = new ArrayList<>();
		collectKeys(json, keys);
		assertThat(keys).as("응답 키: " + body).doesNotContainAnyElementsOf(METRICS_KEYS);
		assertThat(body).doesNotContain(target.id().toString()).doesNotContain(target.name());
	}

	/** 그 기업 별칭의 계정 ID. 앞 문장이 준비하지 않은 기업이면 실패한다. */
	public UUID companyId(String alias) {
		assertThat(this.companies).as("앞 문장이 준비한 기업 " + alias).containsKey(alias);
		return this.companies.get(alias);
	}

	/** 그 기업 별칭으로 로그인한 액세스 토큰. 로그인 문장이 없었으면 실패한다. */
	public String companyToken(String alias) {
		assertThat(this.companyTokens).as("로그인한 기업 " + alias).containsKey(alias);
		return this.companyTokens.get(alias);
	}

	private void logIn(UUID accountId, AccountRole role, String token) {
		this.loggedInAccountId = accountId;
		this.loggedInRole = role;
		this.loggedInToken = token;
	}

	private String loggedInToken() {
		assertThat(this.loggedInToken).as("앞 문장에서 로그인한 계정").isNotNull();
		return this.loggedInToken;
	}

	/** 기업이면 자사 상품, 소비자·운영자면 새 기업의 상품. */
	private TestProduct dashboardProductForLoggedInAccount() {
		assertThat(this.loggedInRole).as("앞 문장에서 로그인한 계정").isNotNull();
		UUID ownerId = (this.loggedInRole == AccountRole.COMPANY) ? this.loggedInAccountId : data().insertCompany();
		return data().insertListedProduct(ownerId, this.clock.instant().minus(LISTED_BEFORE_NOW));
	}

	private UUID insertOperator() {
		return this.jdbc.queryForObject("""
				insert into operator ("loginId", "passwordHash") values (?, 'not-a-real-hash') returning id""",
				UUID.class, "op_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
	}

	/** AI 서버가 다음 인사이트 접수에 새 작업 ID로 202를 주게 한다. */
	private String aiAcceptsNewJob() {
		String jobId = "job-" + UUID.randomUUID();
		this.ai.respond("POST", AI_INSIGHTS_PATH, 202,
				"{\"jobId\":\"" + jobId + "\",\"type\":\"insight\",\"status\":\"CREATED\"}");
		return jobId;
	}

	private String jobId(String alias) {
		assertThat(this.jobs).as("앞 문장이 준비한 작업 " + alias).containsKey(alias);
		return this.jobs.get(alias);
	}

	private static String insightPath(TestProduct product) {
		return COMPANY_PRODUCTS + "/" + product.id() + "/insights";
	}

	private static String metricsPath(TestProduct product) {
		return COMPANY_PRODUCTS + "/" + product.id() + "/metrics";
	}

	private TestProduct product(String alias) {
		assertThat(this.products).as("앞 문장이 준비한 상품 " + alias).containsKey(alias);
		return this.products.get(alias);
	}

	private MetricsTestData data() {
		return new MetricsTestData(this.jdbc);
	}

	private static List<String> componentNames(Class<? extends Record> type) {
		return Arrays.stream(type.getRecordComponents()).map(RecordComponent::getName).toList();
	}

	private static void collectKeys(Object node, List<String> keys) {
		if (node instanceof Map<?, ?> map) {
			map.forEach((key, value) -> {
				keys.add(String.valueOf(key));
				collectKeys(value, keys);
			});
		}
		else if (node instanceof List<?> list) {
			list.forEach((value) -> collectKeys(value, keys));
		}
	}

	/** 역할 문장이 가리키는 API. */
	public enum ApiFeature {

		COMPANY_DASHBOARD, OPERATOR_REVIEW_LIST

	}

}
