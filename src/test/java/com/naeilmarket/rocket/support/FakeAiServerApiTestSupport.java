package com.naeilmarket.rocket.support;

import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;

/**
 * 가짜 AI 서버({@link FakeAiServerConfiguration})를 쓰는 API 테스트의 공통 준비(ROC-196). 인사이트 테스트(ROC-186)와 같은 설정을 가져와
 * 같은 Spring 테스트 컨텍스트(와 AI 작업 메모리 보관소·가짜 서버)를 함께 쓴다. 가짜 서버의 응답과 요청 기록은 테스트마다 지우고, 시계는 테스트가
 * 끝나면 되돌린다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, FakeAiServerConfiguration.class })
public abstract class FakeAiServerApiTestSupport {

	@Autowired
	protected FakeAiServer ai;

	@Autowired
	protected MockMvc mvc;

	@Autowired
	protected JdbcTemplate jdbc;

	@Autowired
	protected JwtTokenService tokens;

	@Autowired
	protected MutableClock clock;

	@BeforeEach
	void resetFakeAiServer() {
		this.ai.reset();
	}

	@AfterEach
	void resetClock() {
		this.clock.reset();
	}

	protected MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, UUID accountId,
			AccountRole role) {
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.tokens.issueAccessToken(accountId, role));
	}

	protected UUID insertCompany() {
		String loginId = "co_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		String bizRegNo = String.valueOf(ThreadLocalRandom.current().nextLong(1_000_000_000L, 10_000_000_000L));
		return this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash") values ('가온식품', ?, ?, 'unused')
				returning id
				""", UUID.class, bizRegNo, loginId);
	}

	protected int insertCategory(int depth, Integer parentId, String name, String amountUnit) {
		return this.jdbc.queryForObject("""
				insert into category (depth, "parentCategoryId", name, "amountUnit", "naverCategoryCode") values (?, ?, ?, ?, 'T-' || gen_random_uuid()) returning id
				""", Integer.class, depth, parentId, name, amountUnit);
	}

	/** 대분류 → 중분류 → 세부 카테고리를 만들고 세 ID를 돌려준다. 세부 카테고리 이름은 {@code leafName}. */
	protected int[] insertCategoryTree(String leafName, String amountUnit) {
		String suffix = UUID.randomUUID().toString();
		int top = insertCategory(1, null, "대분류-" + suffix, "g");
		int middle = insertCategory(2, top, "중분류-" + suffix, "g");
		int leaf = insertCategory(3, middle, leafName, amountUnit);
		return new int[] { top, middle, leaf };
	}

}
