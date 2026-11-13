package com.naeilmarket.rocket.auth.controller;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.config.JwtProperties;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.common.web.RequestIdFilter;

import static com.naeilmarket.rocket.support.RefreshCookieAssertions.assertNoCookieSet;
import static com.naeilmarket.rocket.support.RefreshCookieAssertions.assertRefreshCookieCleared;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * POST /api/v1/auth/refresh·/logout을 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 * refreshToken은 토큰 서비스로 직접 만들어 쿠키에 넣는다. 계정은 테스트가 직접 넣는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AuthApiTests {

	private static final String REFRESH_PATH = "/api/v1/auth/refresh";

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private JwtProperties properties;

	@Test
	@DisplayName("정상 refreshToken 쿠키면 새 accessToken만 돌려주고 쿠키는 다시 심지 않는다")
	void refreshIssuesNewAccessToken() throws Exception {
		UUID companyId = insertCompany("active");

		MvcResult result = refresh(this.tokens.issueRefreshToken(companyId, AccountRole.COMPANY))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(2))
			.andExpect(jsonPath("$.tokenType").value("Bearer"))
			.andReturn();

		Jwt accessToken = this.tokens.accessTokenDecoder()
			.decode(JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken"));
		assertThat(accessToken.getSubject()).isEqualTo(companyId.toString());
		assertThat(accessToken.getClaimAsString("role")).isEqualTo("company");
		assertNoCookieSet(result.getResponse());
	}

	@Test
	@DisplayName("활성 소비자·운영자도 갱신된다")
	void refreshesConsumerAndOperator() throws Exception {
		refresh(this.tokens.issueRefreshToken(insertConsumer("active"), AccountRole.CONSUMER))
			.andExpect(status().isOk());
		refresh(this.tokens.issueRefreshToken(insertOperator(), AccountRole.OPERATOR)).andExpect(status().isOk());
	}

	@Test
	@DisplayName("refreshToken 쿠키가 없으면 401 UNAUTHORIZED다")
	void rejectsMissingCookie() throws Exception {
		expectUnauthorized(this.mvc.perform(post(REFRESH_PATH)));
	}

	@Test
	@DisplayName("만료된 refreshToken은 401 UNAUTHORIZED다")
	void rejectsExpiredRefreshToken() throws Exception {
		UUID companyId = insertCompany("active");
		JwtTokenService fifteenDaysAgo = new JwtTokenService(this.properties,
				Clock.offset(Clock.systemUTC(), Duration.ofDays(-15)));

		expectUnauthorized(refresh(fifteenDaysAgo.issueRefreshToken(companyId, AccountRole.COMPANY)));
	}

	@Test
	@DisplayName("accessToken·가입용 토큰·형식이 깨진 값을 쿠키에 넣으면 401 UNAUTHORIZED다")
	void rejectsNonRefreshTokens() throws Exception {
		UUID companyId = insertCompany("active");

		expectUnauthorized(refresh(this.tokens.issueAccessToken(companyId, AccountRole.COMPANY)));
		expectUnauthorized(refresh(this.tokens.issueSignupToken("kakao", "uid-" + companyId)));
		expectUnauthorized(refresh("not-a-jwt"));
	}

	@Test
	@DisplayName("계정이 없으면 401 UNAUTHORIZED다")
	void rejectsMissingAccount() throws Exception {
		expectUnauthorized(refresh(this.tokens.issueRefreshToken(UUID.randomUUID(), AccountRole.COMPANY)));
		expectUnauthorized(refresh(this.tokens.issueRefreshToken(UUID.randomUUID(), AccountRole.CONSUMER)));
		expectUnauthorized(refresh(this.tokens.issueRefreshToken(UUID.randomUUID(), AccountRole.OPERATOR)));
	}

	@Test
	@DisplayName("정지된 기업은 403 ACCOUNT_SUSPENDED다")
	void rejectsSuspendedCompany() throws Exception {
		UUID companyId = insertCompany("suspended");

		refresh(this.tokens.issueRefreshToken(companyId, AccountRole.COMPANY)).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.error.code").value("ACCOUNT_SUSPENDED"));
	}

	@Test
	@DisplayName("탈퇴한 소비자는 403 ACCOUNT_WITHDRAWN이다")
	void rejectsWithdrawnConsumer() throws Exception {
		UUID consumerId = insertConsumer("withdrawn");

		refresh(this.tokens.issueRefreshToken(consumerId, AccountRole.CONSUMER)).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.error.code").value("ACCOUNT_WITHDRAWN"));
	}

	@Test
	@DisplayName("로그아웃하면 204와 refreshToken 쿠키를 지우는 Set-Cookie를 돌려준다")
	void logoutClearsCookie() throws Exception {
		String refreshToken = this.tokens.issueRefreshToken(insertCompany("active"), AccountRole.COMPANY);

		MvcResult result = this.mvc.perform(post("/api/v1/auth/logout").cookie(new Cookie("refreshToken", refreshToken)))
			.andExpect(status().isNoContent())
			.andReturn();

		assertThat(result.getResponse().getContentAsString()).isEmpty();
		assertRefreshCookieCleared(result.getResponse());
	}

	@Test
	@DisplayName("로그아웃은 쿠키·토큰이 없어도 204다")
	void logoutWithoutCookie() throws Exception {
		MvcResult result = this.mvc.perform(post("/api/v1/auth/logout")).andExpect(status().isNoContent()).andReturn();

		assertRefreshCookieCleared(result.getResponse());
	}

	private ResultActions refresh(String refreshToken) throws Exception {
		return this.mvc.perform(post(REFRESH_PATH).cookie(new Cookie("refreshToken", refreshToken)));
	}

	private static void expectUnauthorized(ResultActions actions) throws Exception {
		MvcResult result = actions.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"))
			.andReturn();
		String requestId = result.getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(requestId).startsWith("req_");
		assertThat(result.getResponse().getContentAsString()).contains("\"requestId\":\"" + requestId + "\"");
		assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
	}

	private UUID insertCompany(String status) {
		String bizRegNo = String.valueOf(ThreadLocalRandom.current().nextLong(1_000_000_000L, 10_000_000_000L));
		return this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash", status)
				values ('가온식품', ?, ?, 'not-used', ?) returning id
				""", UUID.class, bizRegNo, "co_" + randomHex(12), status);
	}

	private UUID insertConsumer(String status) {
		return this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender, status) values (?, '20대', '여', ?) returning id
				""", UUID.class, "nick_" + randomHex(12), status);
	}

	private UUID insertOperator() {
		return this.jdbc.queryForObject("""
				insert into operator ("loginId", "passwordHash") values (?, 'not-used') returning id
				""", UUID.class, "op_" + randomHex(12));
	}

	private static String randomHex(int length) {
		return UUID.randomUUID().toString().replace("-", "").substring(0, length);
	}

}
