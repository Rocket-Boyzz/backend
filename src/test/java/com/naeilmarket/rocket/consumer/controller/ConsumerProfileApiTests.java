package com.naeilmarket.rocket.consumer.controller;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.config.JwtProperties;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.common.web.RequestIdFilter;

import static com.naeilmarket.rocket.support.RefreshCookieAssertions.assertNoCookieSet;
import static com.naeilmarket.rocket.support.RefreshCookieAssertions.assertRefreshCookieIssued;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 가입 완료(PUT /api/v1/consumers/me/profile, 가입용 토큰)와 내 계정(GET /api/v1/consumers/me)을 PostgreSQL 17
 * (Testcontainers)까지 거쳐 확인한다. 가입용 토큰은 토큰 서비스로 직접 만든다(소셜 로그인은 ConsumerOAuthLoginApiTests).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ConsumerProfileApiTests {

	private static final String PROFILE_PATH = "/api/v1/consumers/me/profile";

	private static final String ME_PATH = "/api/v1/consumers/me";

	private static final JwtProperties OTHER_KEY = new JwtProperties("another-key-0123456789abcdef-0123456789",
			Duration.ofMinutes(30), Duration.ofDays(14), Duration.ofMinutes(10));

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private JwtProperties properties;

	@Test
	@DisplayName("가입용 토큰으로 프로필을 보내면 계정·로그인 수단을 만들고 accessToken과 refreshToken 쿠키를 준다")
	void signupTokenCompletesSignup() throws Exception {
		String uid = uniqueUid();
		String nickname = uniqueNickname();

		MvcResult result = completeSignup(this.tokens.issueSignupToken("google", uid),
				profile("  " + nickname + " ", "30대", "여"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(7))
			.andExpect(jsonPath("$.nickname").value(nickname))
			.andExpect(jsonPath("$.ageGroup").value("30대"))
			.andExpect(jsonPath("$.gender").value("여"))
			.andExpect(jsonPath("$.profileComplete").value(true))
			.andExpect(jsonPath("$.tokenType").value("Bearer"))
			.andReturn();

		String body = result.getResponse().getContentAsString();
		String consumerId = JsonPath.read(body, "$.id");
		Jwt accessToken = this.tokens.accessTokenDecoder().decode(JsonPath.read(body, "$.accessToken"));
		assertThat(accessToken.getSubject()).isEqualTo(consumerId);
		assertThat(accessToken.getClaimAsString("role")).isEqualTo("consumer");
		assertRefreshCookieIssued(result.getResponse());
		assertThat(this.jdbc.queryForObject("""
				select count(*) from "consumerIdentity" where "consumerId" = ?::uuid and provider = 'google'
				and "providerUid" = ?
				""", Integer.class, consumerId, uid)).isOne();

		// 가입 직후 받은 accessToken으로 내 계정을 조회할 수 있다.
		this.mvc.perform(get(ME_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken.getTokenValue()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(5))
			.andExpect(jsonPath("$.id").value(consumerId))
			.andExpect(jsonPath("$.nickname").value(nickname))
			.andExpect(jsonPath("$.ageGroup").value("30대"))
			.andExpect(jsonPath("$.gender").value("여"))
			.andExpect(jsonPath("$.profileComplete").value(true));
	}

	@Test
	@DisplayName("같은 가입용 토큰을 두 번 쓰면 두 번째는 409 CONFLICT(재가입)다")
	void sameSignupTokenTwiceIsConflict() throws Exception {
		String signupToken = this.tokens.issueSignupToken("kakao", uniqueUid());
		completeSignup(signupToken, profile(uniqueNickname(), "20대", "남")).andExpect(status().isOk());

		MvcResult result = expectError(completeSignup(signupToken, profile(uniqueNickname(), "20대", "남")), 409,
				"CONFLICT");

		assertThat(result.getResponse().getContentAsString()).contains("이미 가입된 계정입니다.");
		assertNoCookieSet(result.getResponse());
	}

	@Test
	@DisplayName("이미 쓰는 닉네임이면 409 NICKNAME_TAKEN이고 계정을 만들지 않는다")
	void nicknameTaken() throws Exception {
		String nickname = uniqueNickname();
		completeSignup(this.tokens.issueSignupToken("naver", uniqueUid()), profile(nickname, "40대", "여"))
			.andExpect(status().isOk());
		String uid = uniqueUid();

		expectError(completeSignup(this.tokens.issueSignupToken("naver", uid), profile(nickname, "40대", "여")), 409,
				"NICKNAME_TAKEN");

		assertThat(this.jdbc.queryForObject("select count(*) from \"consumerIdentity\" where \"providerUid\" = ?",
				Integer.class, uid)).isZero();
	}

	@Test
	@DisplayName("연령대·성별이 없거나 허용 값이 아니면 가입 규칙대로 400이다")
	void profileValidation() throws Exception {
		String signupToken = this.tokens.issueSignupToken("kakao", uniqueUid());

		expectError(completeSignup(signupToken, "{\"nickname\":\"" + uniqueNickname() + "\"}"), 400,
				"PROFILE_REQUIRED");
		expectError(completeSignup(signupToken, profile(uniqueNickname(), "35세", "여")), 400, "INVALID_PROFILE_VALUE");
		expectError(completeSignup(signupToken, profile(" ", "30대", "여")), 400, "INVALID_INPUT");
		expectError(this.mvc.perform(put(PROFILE_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + signupToken)),
				400, "PROFILE_REQUIRED");
	}

	@Test
	@DisplayName("ROC-165: 연령대 '50대+'로 가입하면 응답과 내 계정의 ageGroup이 '50대+'다")
	void signupWithFiftiesAndOver() throws Exception {
		MvcResult result = completeSignup(this.tokens.issueSignupToken("kakao", uniqueUid()),
				profile(uniqueNickname(), "50대+", "남"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.ageGroup").value("50대+"))
			.andReturn();

		String accessToken = JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken");
		this.mvc.perform(get(ME_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.ageGroup").value("50대+"));
	}

	@Test
	@DisplayName("ROC-165: 6구간 시절 연령대 '50대'·'60세 이상'은 400 INVALID_PROFILE_VALUE다")
	void rejectsSixGroupAgeGroups() throws Exception {
		String signupToken = this.tokens.issueSignupToken("kakao", uniqueUid());

		expectError(completeSignup(signupToken, profile(uniqueNickname(), "50대", "여")), 400, "INVALID_PROFILE_VALUE");
		expectError(completeSignup(signupToken, profile(uniqueNickname(), "60세 이상", "여")), 400,
				"INVALID_PROFILE_VALUE");
	}

	@Test
	@DisplayName("가입용 토큰이 없거나 만료·위조·용도가 다르면 401 UNAUTHORIZED다")
	void rejectsInvalidSignupTokens() throws Exception {
		String body = profile(uniqueNickname(), "30대", "여");
		JwtTokenService elevenMinutesAgo = new JwtTokenService(this.properties,
				Clock.offset(Clock.systemUTC(), Duration.ofMinutes(-11)));
		UUID consumerId = insertConsumer("active");

		expectError(this.mvc.perform(put(PROFILE_PATH).contentType(MediaType.APPLICATION_JSON).content(body)), 401,
				"UNAUTHORIZED");
		expectError(completeSignup(elevenMinutesAgo.issueSignupToken("kakao", uniqueUid()), body), 401,
				"UNAUTHORIZED");
		expectError(completeSignup(new JwtTokenService(OTHER_KEY).issueSignupToken("kakao", uniqueUid()), body), 401,
				"UNAUTHORIZED");
		expectError(completeSignup(this.tokens.issueRefreshToken(consumerId, AccountRole.CONSUMER), body), 401,
				"UNAUTHORIZED");
		expectError(completeSignup("not-a-jwt", body), 401, "UNAUTHORIZED");
	}

	@Test
	@DisplayName("이미 가입한 소비자의 accessToken으로 부르면 409 CONFLICT이고 프로필을 바꾸지 않는다")
	void consumerAccessTokenIsConflict() throws Exception {
		UUID consumerId = insertConsumer("active");

		expectError(completeSignup(this.tokens.issueAccessToken(consumerId, AccountRole.CONSUMER),
				profile(uniqueNickname(), "50대+", "남")), 409, "CONFLICT");

		assertThat(this.jdbc.queryForObject("select \"ageGroup\" from consumer where id = ?", String.class,
				consumerId)).isEqualTo("20대");
	}

	@Test
	@DisplayName("기업·운영자 토큰으로 가입 완료·내 계정을 부르면 403 FORBIDDEN이다")
	void otherRolesAreForbidden() throws Exception {
		for (AccountRole role : new AccountRole[] { AccountRole.COMPANY, AccountRole.OPERATOR }) {
			String accessToken = this.tokens.issueAccessToken(UUID.randomUUID(), role);
			expectError(completeSignup(accessToken, profile(uniqueNickname(), "30대", "여")), 403, "FORBIDDEN");
			expectError(this.mvc.perform(get(ME_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)),
					403, "FORBIDDEN");
		}
	}

	@Test
	@DisplayName("가입용 토큰은 가입 완료 경로 밖에서는 인증 수단이 아니다(401)")
	void signupTokenOnlyWorksOnProfilePath() throws Exception {
		String signupToken = this.tokens.issueSignupToken("kakao", uniqueUid());

		for (MockHttpServletRequestBuilder request : new MockHttpServletRequestBuilder[] { get(ME_PATH),
				get("/api/v1/products"), get("/api/v1/categories"), get("/api/v1/virtual-orders"),
				get("/api/v1/consumers/me/profile"), put("/api/v1/consumers/me/profile/") }) {
			expectError(this.mvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + signupToken)), 401,
					"UNAUTHORIZED");
		}
	}

	@Test
	@DisplayName("가입 완료 경로라도 PUT이 아닌 HEAD·OPTIONS에 가입용 토큰을 보내면 401이다")
	void signupTokenRejectedForOtherMethodsOnProfilePath() throws Exception {
		String signupToken = this.tokens.issueSignupToken("kakao", uniqueUid());

		for (MockHttpServletRequestBuilder request : new MockHttpServletRequestBuilder[] { head(PROFILE_PATH),
				options(PROFILE_PATH) }) {
			MvcResult result = this.mvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + signupToken))
				.andExpect(status().isUnauthorized())
				.andReturn();
			assertNoCookieSet(result.getResponse());
		}
	}

	@Test
	@DisplayName("탈퇴한 소비자가 내 계정을 조회하면 403 ACCOUNT_WITHDRAWN, 계정이 없으면 401 UNAUTHORIZED다")
	void meRejectsWithdrawnOrMissing() throws Exception {
		expectError(me(insertConsumer("withdrawn")), 403, "ACCOUNT_WITHDRAWN");
		expectError(me(UUID.randomUUID()), 401, "UNAUTHORIZED");
		expectError(this.mvc.perform(get(ME_PATH)), 401, "UNAUTHORIZED");
	}

	private ResultActions completeSignup(String bearerToken, String body) throws Exception {
		return this.mvc.perform(put(PROFILE_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body));
	}

	private ResultActions me(UUID consumerId) throws Exception {
		return this.mvc.perform(get(ME_PATH).header(HttpHeaders.AUTHORIZATION,
				"Bearer " + this.tokens.issueAccessToken(consumerId, AccountRole.CONSUMER)));
	}

	private static String profile(String nickname, String ageGroup, String gender) {
		return "{\"nickname\":\"" + nickname + "\",\"ageGroup\":\"" + ageGroup + "\",\"gender\":\"" + gender + "\"}";
	}

	private static MvcResult expectError(ResultActions actions, int status, String code) throws Exception {
		MvcResult result = actions.andExpect(status().is(status))
			.andExpect(jsonPath("$.error.code").value(code))
			.andReturn();
		String requestId = result.getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(requestId).startsWith("req_");
		assertThat(result.getResponse().getContentAsString()).contains("\"requestId\":\"" + requestId + "\"");
		return result;
	}

	private UUID insertConsumer(String status) {
		return this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender, status) values (?, '20대', '여', ?) returning id
				""", UUID.class, uniqueNickname(), status);
	}

	private static String uniqueNickname() {
		return "nick_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
	}

	private static String uniqueUid() {
		return "uid-" + UUID.randomUUID();
	}

}
