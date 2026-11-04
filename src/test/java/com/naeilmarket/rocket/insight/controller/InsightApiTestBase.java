package com.naeilmarket.rocket.insight.controller;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.dashboard.MetricsTestData;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;
import com.naeilmarket.rocket.support.FakeAiServer;
import com.naeilmarket.rocket.support.FakeAiServer.RecordedRequest;
import com.naeilmarket.rocket.support.FakeAiServerConfiguration;
import com.naeilmarket.rocket.support.MutableClock;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 인사이트 접수·작업 조회 API 테스트(ROC-186)가 함께 쓰는 준비. PostgreSQL 17(Testcontainers)과 가짜 AI 서버(실제 소켓)를 쓴다.
 *
 * <p>
 * 진열 시각은 2026-10-26 10:00 KST, 오늘은 2026-11-08 12:00 KST로 시계를 멈춘다(운영 기간 2026-10-26 ~ 2026-11-08). 작업은 서버 메모리에
 * 남으므로 테스트마다 새 기업·상품·작업 ID를 쓰고, 가짜 AI 서버는 테스트마다 비운다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, FakeAiServerConfiguration.class })
abstract class InsightApiTestBase {

	static final Instant LISTED_AT = Instant.parse("2026-10-26T01:00:00Z");

	static final Instant NOW = Instant.parse("2026-11-08T03:00:00Z");

	/** 운영 기간 안의 한 시각(2026-10-28 12:00 KST). */
	static final Instant IN_PERIOD = Instant.parse("2026-10-28T03:00:00Z");

	static final String INSIGHTS_PATH = "/ai/v1/insights";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	JwtTokenService tokens;

	@Autowired
	MutableClock clock;

	@Autowired
	FakeAiServer ai;

	MetricsTestData data;

	@BeforeEach
	void prepare() {
		this.clock.fixAt(NOW);
		this.ai.reset();
		this.data = new MetricsTestData(this.jdbc);
	}

	@AfterEach
	void resetClock() {
		this.clock.reset();
	}

	/** 기업 하나와 그 기업의 진열 상품. 조회자는 따로 넣는다. */
	Owned ownedProduct() {
		UUID companyId = this.data.insertCompany();
		return new Owned(companyId, token(companyId), this.data.insertListedProduct(companyId, LISTED_AT));
	}

	/** 기간 안에 조회한 고유 소비자가 {@code viewers}명인 자사 상품. */
	Owned ownedProductWithViewers(int viewers) {
		Owned owned = ownedProduct();
		for (int i = 0; i < viewers; i++) {
			this.data.view(owned.product(), this.data.insertConsumer(), IN_PERIOD);
		}
		return owned;
	}

	String token(UUID companyId) {
		return this.tokens.issueAccessToken(companyId, AccountRole.COMPANY);
	}

	static String newJobId() {
		return "job-" + UUID.randomUUID();
	}

	/** AI 서버가 이 작업 ID로 접수 응답(202)을 주게 한다. */
	void aiAccepts(String jobId) {
		this.ai.respond("POST", INSIGHTS_PATH, 202, "{\"jobId\":\"" + jobId + "\",\"type\":\"insight\",\"status\":\"CREATED\"}");
	}

	/** AI 서버의 작업 조회 응답. {@code extraJson}은 {@code ,"result":{...}}처럼 앞에 쉼표를 붙인 추가 필드다. */
	void aiJobIs(String jobId, String status, String extraJson) {
		this.ai.respond("GET", jobPath(jobId), 200,
				"{\"jobId\":\"" + jobId + "\",\"type\":\"insight\",\"status\":\"" + status + "\"" + extraJson + "}");
	}

	static String jobPath(String jobId) {
		return "/ai/v1/jobs/" + jobId;
	}

	MvcResult submit(Owned owned, String body) throws Exception {
		return submit(owned.product(), owned.token(), body);
	}

	MvcResult submit(TestProduct product, String token, String body) throws Exception {
		var request = post("/api/v1/company/products/" + product.id() + "/insights")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
		if (body != null) {
			request.contentType(MediaType.APPLICATION_JSON).content(body);
		}
		return this.mvc.perform(request).andReturn();
	}

	MvcResult getJob(String token, String jobId) throws Exception {
		return this.mvc.perform(get("/api/v1/ai-jobs/" + jobId).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
			.andReturn();
	}

	static String bodyOf(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
	}

	static String text(MvcResult result, String path) throws Exception {
		return JsonPath.read(bodyOf(result), path);
	}

	static String errorCode(MvcResult result) throws Exception {
		return text(result, "$.error.code");
	}

	int aiPostCount() {
		return this.ai.requests("POST", INSIGHTS_PATH).size();
	}

	int aiGetCount(String jobId) {
		return this.ai.requests("GET", jobPath(jobId)).size();
	}

	RecordedRequest lastAiPost() {
		var posts = this.ai.requests("POST", INSIGHTS_PATH);
		return posts.get(posts.size() - 1);
	}

	/** 접수 응답에서 jobId. */
	static String acceptedJobId(MvcResult result) throws Exception {
		return text(result, "$.jobId");
	}

	record Owned(UUID companyId, String token, TestProduct product) {
	}

}
