package com.naeilmarket.rocket.ideaanalysis.controller;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.support.FakeAiServerApiTestSupport;
import com.naeilmarket.rocket.support.FakeNaverServer;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 1차 아이디어 분석(ROC-195) API 테스트 공통 준비. 가짜 AI 서버와 같은 컨텍스트의 가짜 네이버 서버를 쓴다. 보관소의 jobId는 겹치면 안 되므로 테스트마다
 * 새 AI jobId를 쓰고, 네이버 분야 코드도 다른 테스트의 카테고리와 겹치지 않게 무작위로 만든다.
 */
abstract class IdeaAnalysisApiTestSupport extends FakeAiServerApiTestSupport {

	static final String IDEA_ANALYSES = "/api/v1/idea-analyses";

	static final String AI_SUBMIT = "/ai/v1/idea-analyses";

	static final String AI_JOBS = "/api/v1/ai-jobs/";

	static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	protected FakeNaverServer naver;

	@BeforeEach
	void resetFakeNaverServer() {
		this.naver.reset();
	}

	/** 대분류 → 중분류 → 세부 카테고리를 만들고 세부 카테고리에 무작위 네이버 분야 코드를 넣는다. [대, 중, 소] ID. */
	protected int[] insertLeafWithCode(String leafName) {
		int[] tree = insertCategoryTree(leafName, "g");
		setNaverCode(tree[2], randomCode());
		return tree;
	}

	protected void setNaverCode(int categoryId, String code) {
		this.jdbc.update("update category set \"naverCategoryCode\" = ? where id = ?", code, categoryId);
	}

	protected String naverCode(int categoryId) {
		return this.jdbc.queryForObject("select \"naverCategoryCode\" from category where id = ?", String.class,
				categoryId);
	}

	protected String categoryName(int categoryId) {
		return this.jdbc.queryForObject("select name from category where id = ?", String.class, categoryId);
	}

	protected static String randomCode() {
		return "9" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
	}

	/** AI 서버가 새 jobId로 접수 응답(202)을 주게 한다. */
	protected String aiAccepts(String status) {
		String aiJobId = "ai-idea-" + UUID.randomUUID();
		this.ai.respond("POST", AI_SUBMIT, 202,
				"{\"jobId\":\"" + aiJobId + "\",\"type\":\"idea_analysis\",\"status\":\"" + status + "\"}");
		return aiJobId;
	}

	/** 접수하고 202 응답의 jobId를 돌려준다. */
	protected String submit(UUID companyId, String oneLiner) throws Exception {
		MvcResult result = this.mvc
			.perform(as(post(IDEA_ANALYSES), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(java.util.Map.of("oneLiner", oneLiner))))
			.andExpect(status().isAccepted())
			.andReturn();
		return JsonPath.read(result.getResponse().getContentAsString(), "$.jobId");
	}

	/** 백그라운드(네이버 단계 스레드풀)가 끝날 때까지 기다린다. 5초 안에 개수가 차지 않으면 실패다. */
	protected static <T> List<T> await(Supplier<List<T>> requests, int count) throws InterruptedException {
		long deadline = System.nanoTime() + 5_000_000_000L;
		List<T> current = requests.get();
		while (current.size() < count && System.nanoTime() < deadline) {
			Thread.sleep(20);
			current = requests.get();
		}
		assertThat(current).hasSize(count);
		return current;
	}

}
