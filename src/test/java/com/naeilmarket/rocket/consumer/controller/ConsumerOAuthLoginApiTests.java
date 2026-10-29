package com.naeilmarket.rocket.consumer.controller;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.common.web.RequestIdFilter;
import com.naeilmarket.rocket.consumer.entity.OAuthProvider;
import com.naeilmarket.rocket.support.FakeOAuthServer;
import com.naeilmarket.rocket.support.FakeOAuthServer.RecordedRequest;

import static com.naeilmarket.rocket.support.RefreshCookieAssertions.assertNoCookieSet;
import static com.naeilmarket.rocket.support.RefreshCookieAssertions.assertRefreshCookieIssued;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * POST /api/v1/consumers/oauth/{provider}를 PostgreSQL 17(Testcontainers)과 가짜 제공자 서버({@link FakeOAuthServer})로
 * 확인한다. 제공자 엔드포인트 주소만 가짜 서버로 바꾸고, 요청 변수·응답 모양은 각 제공자 공식 문서 기준이다.
 * 제공자 응답에는 이메일·이름 같은 개인정보를 일부러 넣어 저장·응답되지 않는지 확인한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class ConsumerOAuthLoginApiTests {

	private static final FakeOAuthServer PROVIDER = FakeOAuthServer.start();

	private static final String REDIRECT_URI = "http://localhost:5173/oauth/callback";

	private static final String CLIENT_SECRET_PREFIX = "test-secret-do-not-log-";

	private static final String PROVIDER_ACCESS_TOKEN = "provider-access-token-do-not-log";

	private static final String AUTHORIZATION_CODE = "authorization-code-do-not-log";

	private static final String EMAIL = "private-person@example.com";

	private static final String REAL_NAME = "홍길동실명";

	/** 읽기 제한 시간. 지연 응답 테스트가 오래 걸리지 않게 짧게 둔다. */
	private static final Duration READ_TIMEOUT = Duration.ofMillis(700);

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@DynamicPropertySource
	static void oauthProperties(DynamicPropertyRegistry registry) {
		for (String provider : List.of("kakao", "naver", "google")) {
			registry.add("rocket.oauth." + provider + ".client-id", () -> "test-client-" + provider);
			registry.add("rocket.oauth." + provider + ".client-secret", () -> CLIENT_SECRET_PREFIX + provider);
			registry.add("rocket.oauth." + provider + ".token-uri", () -> PROVIDER.url(tokenPath(provider)));
			registry.add("rocket.oauth." + provider + ".user-info-uri", () -> PROVIDER.url(userInfoPath(provider)));
		}
		registry.add("rocket.oauth.allowed-redirect-uris", () -> REDIRECT_URI + ",https://naeil.example/oauth/callback");
		registry.add("rocket.oauth.read-timeout", () -> READ_TIMEOUT.toMillis() + "ms");
		registry.add("rocket.oauth.connect-timeout", () -> "1s");
	}

	@BeforeEach
	void resetProvider() {
		PROVIDER.reset();
	}

	static Stream<Arguments> providers() {
		return Stream.of(Arguments.of(OAuthProvider.KAKAO), Arguments.of(OAuthProvider.NAVER),
				Arguments.of(OAuthProvider.GOOGLE));
	}

	@ParameterizedTest
	@EnumSource(OAuthProvider.class)
	@DisplayName("처음 온 소비자는 가입용 토큰만 받고 계정·쿠키는 만들지 않는다")
	void newConsumerGetsSignupToken(OAuthProvider provider) throws Exception {
		String uid = stubSuccess(provider);

		MvcResult result = login(provider.code(), REDIRECT_URI).andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(3))
			.andExpect(jsonPath("$.isNew").value(true))
			.andExpect(jsonPath("$.profileComplete").value(false))
			.andReturn();

		String signupToken = JsonPath.read(result.getResponse().getContentAsString(), "$.signupToken");
		assertThat(this.tokens.verifySignupToken(signupToken)).get()
			.satisfies((claims) -> {
				assertThat(claims.provider()).isEqualTo(provider.code());
				assertThat(claims.providerUid()).isEqualTo(uid);
			});
		assertNoCookieSet(result.getResponse());
		assertThat(identityCount(provider, uid)).isZero();
		assertNoPersonalData(result.getResponse().getContentAsString());
	}

	@ParameterizedTest
	@EnumSource(OAuthProvider.class)
	@DisplayName("같은 provider + providerUid가 있으면 그 계정으로 로그인하고 lastLoginAt을 갱신한다")
	void existingConsumerLogsIn(OAuthProvider provider) throws Exception {
		String uid = stubSuccess(provider);
		UUID consumerId = insertConsumer("active", provider, uid);
		Instant before = Instant.now().minusSeconds(1);

		MvcResult result = login(provider.code(), REDIRECT_URI).andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(5))
			.andExpect(jsonPath("$.tokenType").value("Bearer"))
			.andExpect(jsonPath("$.isNew").value(false))
			.andExpect(jsonPath("$.profileComplete").value(true))
			.andExpect(jsonPath("$.consumer.length()").value(4))
			.andExpect(jsonPath("$.consumer.id").value(consumerId.toString()))
			.andExpect(jsonPath("$.consumer.ageGroup").value("30대"))
			.andExpect(jsonPath("$.consumer.gender").value("여"))
			.andReturn();

		Jwt accessToken = this.tokens.accessTokenDecoder()
			.decode(JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken"));
		assertThat(accessToken.getSubject()).isEqualTo(consumerId.toString());
		assertThat(accessToken.getClaimAsString("role")).isEqualTo("consumer");
		assertRefreshCookieIssued(result.getResponse());
		Instant lastLoginAt = this.jdbc.queryForObject("select \"lastLoginAt\" from consumer where id = ?",
				Instant.class, consumerId);
		assertThat(lastLoginAt).isAfter(before);
		assertNoPersonalData(result.getResponse().getContentAsString());
	}

	@ParameterizedTest
	@EnumSource(OAuthProvider.class)
	@DisplayName("탈퇴한 계정이면 403 ACCOUNT_WITHDRAWN이고 토큰·쿠키를 주지 않는다")
	void withdrawnConsumerIsRejected(OAuthProvider provider) throws Exception {
		String uid = stubSuccess(provider);
		insertConsumer("withdrawn", provider, uid);

		MvcResult result = expectError(login(provider.code(), REDIRECT_URI), 403, "ACCOUNT_WITHDRAWN");

		assertThat(result.getResponse().getContentAsString()).doesNotContain("accessToken")
			.doesNotContain("signupToken");
		assertNoCookieSet(result.getResponse());
	}

	@Test
	@DisplayName("다른 제공자의 같은 고유 ID는 별도 계정이다(같은 제공자만 연결)")
	void otherProviderIsSeparateAccount() throws Exception {
		String uid = stubSuccess(OAuthProvider.GOOGLE);
		insertConsumer("active", OAuthProvider.KAKAO, uid);

		login("google", REDIRECT_URI).andExpect(status().isOk()).andExpect(jsonPath("$.isNew").value(true));
	}

	@Test
	@DisplayName("소셜 로그인 → 가입 완료 → 다시 로그인하면 같은 계정으로 로그인한다")
	void fullSignupFlow() throws Exception {
		stubSuccess(OAuthProvider.NAVER);
		String signupToken = JsonPath.read(
				login("naver", REDIRECT_URI).andReturn().getResponse().getContentAsString(), "$.signupToken");

		MvcResult signup = this.mvc
			.perform(put("/api/v1/consumers/me/profile").header(HttpHeaders.AUTHORIZATION, "Bearer " + signupToken)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"nickname\":\"" + uniqueNickname() + "\",\"ageGroup\":\"20대\",\"gender\":\"남\"}"))
			.andExpect(status().isOk())
			.andReturn();
		String consumerId = JsonPath.read(signup.getResponse().getContentAsString(), "$.id");

		login("naver", REDIRECT_URI).andExpect(status().isOk())
			.andExpect(jsonPath("$.isNew").value(false))
			.andExpect(jsonPath("$.consumer.id").value(consumerId))
			.andExpect(jsonPath("$.consumer.ageGroup").value("20대"));
	}

	@ParameterizedTest
	@MethodSource("providers")
	@DisplayName("제공자 문서대로 토큰 요청 변수와 Bearer 헤더를 보낸다")
	void sendsDocumentedParameters(OAuthProvider provider) throws Exception {
		stubSuccess(provider);

		login(provider.code(), REDIRECT_URI).andExpect(status().isOk());

		RecordedRequest token = PROVIDER.requestsTo(tokenPath(provider.code())).get(0);
		assertThat(token.method()).isEqualTo("POST");
		assertThat(token.contentType()).startsWith("application/x-www-form-urlencoded");
		Map<String, String> expected = switch (provider) {
			case KAKAO -> Map.of("grant_type", "authorization_code", "client_id", "test-client-kakao", "redirect_uri",
					REDIRECT_URI, "code", AUTHORIZATION_CODE, "client_secret", CLIENT_SECRET_PREFIX + "kakao");
			case NAVER -> Map.of("grant_type", "authorization_code", "client_id", "test-client-naver",
					"client_secret", CLIENT_SECRET_PREFIX + "naver", "code", AUTHORIZATION_CODE, "state", "state-123");
			case GOOGLE -> Map.of("code", AUTHORIZATION_CODE, "client_id", "test-client-google", "client_secret",
					CLIENT_SECRET_PREFIX + "google", "redirect_uri", REDIRECT_URI, "grant_type", "authorization_code");
		};
		assertThat(token.form()).isEqualTo(expected);

		RecordedRequest userInfo = PROVIDER.requestsTo(userInfoPath(provider.code())).get(0);
		assertThat(userInfo.method()).isEqualTo("GET");
		assertThat(userInfo.authorization()).isEqualTo("Bearer " + PROVIDER_ACCESS_TOKEN + "-" + provider.code());
	}

	@ParameterizedTest
	@ValueSource(strings = { "apple", "KAKAO", "facebook" })
	@DisplayName("지원하지 않는 제공자는 400 UNSUPPORTED_PROVIDER이고 제공자를 부르지 않는다")
	void rejectsUnsupportedProvider(String provider) throws Exception {
		expectError(login(provider, REDIRECT_URI), 400, "UNSUPPORTED_PROVIDER");
		assertThat(PROVIDER.requests()).isEmpty();
	}

	@Test
	@DisplayName("본문이 없어도 제공자 확인이 먼저다")
	void unsupportedProviderWithoutBody() throws Exception {
		expectError(this.mvc.perform(post("/api/v1/consumers/oauth/apple")), 400, "UNSUPPORTED_PROVIDER");
	}

	@ParameterizedTest
	@ValueSource(strings = { "https://evil.example/oauth/callback", "http://localhost:5173/oauth/callback/",
			"http://localhost:5173/oauth/callback?next=x", "HTTP://localhost:5173/oauth/callback" })
	@DisplayName("허용 목록에 정확히 없는 redirectUri는 400 INVALID_INPUT이고 인가 코드를 교환하지 않는다")
	void rejectsUnlistedRedirectUri(String redirectUri) throws Exception {
		stubSuccess(OAuthProvider.KAKAO);

		MvcResult result = expectError(login("kakao", redirectUri), 400, "INVALID_INPUT");

		assertThat((List<String>) JsonPath.read(result.getResponse().getContentAsString(),
				"$.error.details.fields[*].field")).containsExactly("redirectUri");
		assertThat(PROVIDER.requests()).isEmpty();
	}

	@Test
	@DisplayName("허용 목록의 다른 주소도 쓸 수 있다")
	void acceptsSecondAllowedRedirectUri() throws Exception {
		stubSuccess(OAuthProvider.GOOGLE);

		login("google", "https://naeil.example/oauth/callback").andExpect(status().isOk());
	}

	@Test
	@DisplayName("인가 코드·redirectUri가 비었으면 400 INVALID_INPUT이고 빈 항목을 모두 알려 준다")
	void rejectsMissingFields() throws Exception {
		MvcResult result = expectError(this.mvc.perform(post("/api/v1/consumers/oauth/kakao")
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"code\":\" \"}")), 400, "INVALID_INPUT");

		assertThat((List<String>) JsonPath.read(result.getResponse().getContentAsString(),
				"$.error.details.fields[*].field")).containsExactly("code", "redirectUri");
		assertThat(PROVIDER.requests()).isEmpty();
	}

	@Test
	@DisplayName("네이버는 state가 없으면 400 INVALID_INPUT이다(토큰 발급 때 필수)")
	void naverRequiresState() throws Exception {
		stubSuccess(OAuthProvider.NAVER);

		MvcResult result = expectError(this.mvc.perform(post("/api/v1/consumers/oauth/naver")
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"code\":\"abc\",\"redirectUri\":\"" + REDIRECT_URI + "\"}")), 400, "INVALID_INPUT");

		assertThat((List<String>) JsonPath.read(result.getResponse().getContentAsString(),
				"$.error.details.fields[*].field")).containsExactly("state");
		assertThat(PROVIDER.requests()).isEmpty();
	}

	@Test
	@DisplayName("카카오·Google이 invalid_grant로 인가 코드를 거부하면 400 INVALID_INPUT(code)이고 제공자 설명은 응답에 없다")
	void invalidGrantIsBadRequest() throws Exception {
		PROVIDER.respond(tokenPath("kakao"), 400, """
				{"error":"invalid_grant","error_description":"authorization code not found for code=%s","error_code":"KOE320"}
				""".formatted(AUTHORIZATION_CODE));
		PROVIDER.respond(tokenPath("google"), 400, "{\"error\":\"invalid_grant\",\"error_description\":\"Bad Request\"}");

		for (String provider : List.of("kakao", "google")) {
			MvcResult result = expectError(login(provider, REDIRECT_URI), 400, "INVALID_INPUT");
			String body = result.getResponse().getContentAsString();
			assertThat((List<String>) JsonPath.read(body, "$.error.details.fields[*].field")).containsExactly("code");
			assertThat(body).doesNotContain("KOE320").doesNotContain(AUTHORIZATION_CODE).doesNotContain("Bad Request");
		}
		assertThat(PROVIDER.requestsTo(userInfoPath("kakao"))).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "invalid_request", "unauthorized_client" })
	@DisplayName("네이버가 HTTP 200 본문의 error로 인가 코드를 거부해도 400 INVALID_INPUT(code)이다")
	void naverErrorInOkBodyIsBadRequest(String error, CapturedOutput output) throws Exception {
		PROVIDER.respond(tokenPath("naver"), 200,
				"{\"error\":\"" + error + "\",\"error_description\":\"no valid data in session\"}");

		MvcResult result = expectError(login("naver", REDIRECT_URI), 400, "INVALID_INPUT");

		assertThat((List<String>) JsonPath.read(result.getResponse().getContentAsString(),
				"$.error.details.fields[*].field")).containsExactly("code");
		// unauthorized_client는 키 설정 오류일 수도 있어 WARN, invalid_request는 INFO로 남긴다.
		String logLine = output.getAll()
			.lines()
			.filter((line) -> line.contains("OAuth authorization request rejected"))
			.findFirst()
			.orElseThrow();
		assertThat(logLine).contains("naver rejected the authorization request: " + error)
			.contains(error.equals("unauthorized_client") ? "WARN" : "INFO")
			.doesNotContain("no valid data in session");
	}

	@Test
	@DisplayName("Google 토큰 교환이 redirect_uri_mismatch면 400 INVALID_INPUT(redirectUri)이다")
	void googleRedirectUriMismatchIsBadRequest() throws Exception {
		PROVIDER.respond(tokenPath("google"), 400,
				"{\"error\":\"redirect_uri_mismatch\",\"error_description\":\"Bad Request\"}");

		MvcResult result = expectError(login("google", REDIRECT_URI), 400, "INVALID_INPUT");

		assertThat((List<String>) JsonPath.read(result.getResponse().getContentAsString(),
				"$.error.details.fields[*].field")).containsExactly("redirectUri");
		assertThat(PROVIDER.requestsTo(userInfoPath("google"))).isEmpty();
	}

	@Test
	@DisplayName("카카오는 redirect_uri_mismatch를 토큰 오류로 쓰지 않아(KOE303은 invalid_grant) 500 INTERNAL_ERROR다")
	void kakaoUndocumentedRedirectErrorIsInternalError() throws Exception {
		PROVIDER.respond(tokenPath("kakao"), 400, "{\"error\":\"redirect_uri_mismatch\"}");

		expectError(login("kakao", REDIRECT_URI), 500, "INTERNAL_ERROR");
	}

	@Test
	@DisplayName("제공자 error 값은 허용 문자만 남기고 64자에서 잘라 로그에 남긴다")
	void providerErrorIsSanitizedInLogs(CapturedOutput output) throws Exception {
		String injected = "bad \\\"code\\n2026-10-29 ERROR forged-line <script>" + "x".repeat(100);
		PROVIDER.respond(tokenPath("kakao"), 401, "{\"error\":\"" + injected + "\"}");

		expectError(login("kakao", REDIRECT_URI), 500, "INTERNAL_ERROR");

		String expected = "badcode2026-10-29ERRORforged-linescript" + "x".repeat(100);
		expected = expected.substring(0, 64);
		assertThat(output.getAll()).contains("kakao token request failed: status 401, error " + expected)
			.doesNotContain("error " + expected + "x")
			.doesNotContain("forged-line <script>")
			.doesNotContain("x".repeat(65));
	}

	static Stream<Arguments> providerFailures() {
		return Stream.of(
				Arguments.of("토큰 엔드포인트 5xx", tokenPath("kakao"), 503, "{\"error\":\"temporarily_unavailable\"}"),
				Arguments.of("토큰 엔드포인트 5xx(본문 없음)", tokenPath("kakao"), 500, ""),
				Arguments.of("클라이언트 인증 실패(invalid_client)", tokenPath("kakao"), 401,
						"{\"error\":\"invalid_client\",\"error_code\":\"KOE010\"}"),
				Arguments.of("토큰 응답이 JSON이 아님", tokenPath("kakao"), 200, "<html>gateway</html>"),
				Arguments.of("토큰 응답에 access_token 없음", tokenPath("kakao"), 200, "{\"token_type\":\"bearer\"}"),
				Arguments.of("사용자 정보 5xx", userInfoPath("kakao"), 500, "{}"),
				Arguments.of("사용자 정보 401", userInfoPath("kakao"), 401, "{\"msg\":\"this access token does not exist\"}"),
				Arguments.of("사용자 정보에 id 없음", userInfoPath("kakao"), 200, "{\"properties\":{}}"),
				Arguments.of("사용자 정보 id가 소수", userInfoPath("kakao"), 200, "{\"id\":1.5}"));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("providerFailures")
	@DisplayName("제공자 장애·응답 형식 이상은 500 INTERNAL_ERROR이고 가입용 토큰·계정을 만들지 않는다")
	void providerFailureIsInternalError(String name, String path, int status, String body, CapturedOutput output)
			throws Exception {
		stubSuccess(OAuthProvider.KAKAO);
		PROVIDER.respond(path, status, body);

		MvcResult result = expectError(login("kakao", REDIRECT_URI), 500, "INTERNAL_ERROR");

		assertThat(result.getResponse().getContentAsString()).doesNotContain("signupToken");
		assertThat(output.getAll()).contains("OAuth provider call failed: kakao");
		assertNoSecretsLogged(output);
	}

	@Test
	@DisplayName("네이버 resultcode가 00이 아니면 500 INTERNAL_ERROR다")
	void naverResultCodeFailure() throws Exception {
		stubSuccess(OAuthProvider.NAVER);
		PROVIDER.respond(userInfoPath("naver"), 200,
				"{\"resultcode\":\"024\",\"message\":\"Authentication failed\",\"response\":{\"id\":\"x\"}}");

		expectError(login("naver", REDIRECT_URI), 500, "INTERNAL_ERROR");
	}

	@Test
	@DisplayName("제공자 응답이 읽기 제한 시간을 넘으면 기다리지 않고 500 INTERNAL_ERROR다(재시도 없음)")
	void providerTimeout(CapturedOutput output) throws Exception {
		stubSuccess(OAuthProvider.GOOGLE);
		PROVIDER.respond(tokenPath("google"), 200, "{\"access_token\":\"late\"}", READ_TIMEOUT.toMillis() * 3);

		long started = System.nanoTime();
		expectError(login("google", REDIRECT_URI), 500, "INTERNAL_ERROR");
		Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

		assertThat(elapsed).isLessThan(READ_TIMEOUT.multipliedBy(3));
		assertThat(PROVIDER.requestsTo(tokenPath("google"))).hasSize(1);
		assertThat(output.getAll()).contains("OAuth provider call failed: google token request failed: ")
			.contains("TimeoutException");
	}

	@Test
	@DisplayName("헤더는 바로 오고 본문이 늦어도 호출 전체가 읽기 제한 시간 안에 끝난다")
	void slowBodyIsBoundedByReadTimeout() throws Exception {
		stubSuccess(OAuthProvider.KAKAO);
		PROVIDER.respondWithSlowBody(userInfoPath("kakao"), 200, "{\"id\":1}", READ_TIMEOUT.toMillis() * 3);

		long started = System.nanoTime();
		expectError(login("kakao", REDIRECT_URI), 500, "INTERNAL_ERROR");
		Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

		assertThat(elapsed).isLessThan(READ_TIMEOUT.multipliedBy(3));
	}

	@Test
	@DisplayName("성공·실패 모두 클라이언트 시크릿·제공자 토큰·인가 코드·개인정보를 로그에 남기지 않는다")
	void doesNotLogSecrets(CapturedOutput output) throws Exception {
		stubSuccess(OAuthProvider.KAKAO);
		login("kakao", REDIRECT_URI).andExpect(status().isOk());
		PROVIDER.respond(tokenPath("kakao"), 400, "{\"error\":\"invalid_grant\",\"error_description\":\"code="
				+ AUTHORIZATION_CODE + "\"}");
		login("kakao", REDIRECT_URI).andExpect(status().isBadRequest());

		assertThat(output.getAll()).contains("OAuth authorization request rejected: kakao rejected the authorization "
				+ "request: invalid_grant");
		assertNoSecretsLogged(output);
	}

	/**
	 * 제공자별 성공 응답을 정하고 고유 ID를 돌려준다. 사용자 정보에는 이메일·이름 등을 일부러 넣는다.
	 */
	private static String stubSuccess(OAuthProvider provider) {
		String code = provider.code();
		PROVIDER.respond(tokenPath(code), 200, """
				{"access_token":"%s-%s","token_type":"bearer","refresh_token":"provider-refresh","expires_in":3600}
				""".formatted(PROVIDER_ACCESS_TOKEN, code));
		String uid;
		String userInfo;
		switch (provider) {
			case KAKAO -> {
				long id = Math.abs(UUID.randomUUID().getMostSignificantBits() >> 8);
				uid = Long.toString(id);
				userInfo = """
						{"id":%d,"connected_at":"2026-10-29T00:00:00Z","properties":{"nickname":"%s"},
						 "kakao_account":{"email":"%s","name":"%s","age_range":"30~39","gender":"female"}}
						""".formatted(id, REAL_NAME, EMAIL, REAL_NAME);
			}
			case NAVER -> {
				uid = "naver-" + UUID.randomUUID();
				userInfo = """
						{"resultcode":"00","message":"success","response":{"id":"%s","email":"%s","name":"%s",
						 "nickname":"%s","gender":"F","age":"30-39","mobile":"010-0000-0000"}}
						""".formatted(uid, EMAIL, REAL_NAME, REAL_NAME);
			}
			case GOOGLE -> {
				uid = Long.toString(Math.abs(UUID.randomUUID().getLeastSignificantBits()));
				userInfo = """
						{"sub":"%s","email":"%s","email_verified":true,"name":"%s","picture":"https://x.example/p.png"}
						""".formatted(uid, EMAIL, REAL_NAME);
			}
			default -> throw new IllegalArgumentException();
		}
		PROVIDER.respond(userInfoPath(code), 200, userInfo);
		return uid;
	}

	private ResultActions login(String provider, String redirectUri) throws Exception {
		return this.mvc.perform(post("/api/v1/consumers/oauth/" + provider).contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"code":"%s","redirectUri":"%s","state":"state-123"}
					""".formatted(AUTHORIZATION_CODE, redirectUri)));
	}

	private static MvcResult expectError(ResultActions actions, int status, String code) throws Exception {
		MvcResult result = actions.andExpect(status().is(status))
			.andExpect(jsonPath("$.error.code").value(code))
			.andReturn();
		String requestId = result.getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(result.getResponse().getContentAsString()).contains("\"requestId\":\"" + requestId + "\"");
		return result;
	}

	private static void assertNoPersonalData(String body) {
		assertThat(body).doesNotContain(EMAIL).doesNotContain(REAL_NAME).doesNotContain("010-0000-0000");
	}

	private static void assertNoSecretsLogged(CapturedOutput output) {
		assertThat(output.getAll()).doesNotContain(CLIENT_SECRET_PREFIX)
			.doesNotContain(PROVIDER_ACCESS_TOKEN)
			.doesNotContain(AUTHORIZATION_CODE)
			.doesNotContain(EMAIL)
			.doesNotContain(REAL_NAME);
	}

	private UUID insertConsumer(String status, OAuthProvider provider, String uid) {
		UUID consumerId = this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender, status) values (?, '30대', '여', ?) returning id
				""", UUID.class, uniqueNickname(), status);
		this.jdbc.update("""
				insert into "consumerIdentity" ("consumerId", provider, "providerUid") values (?, ?, ?)
				""", consumerId, provider.code(), uid);
		return consumerId;
	}

	private int identityCount(OAuthProvider provider, String uid) {
		return this.jdbc.queryForObject(
				"select count(*) from \"consumerIdentity\" where provider = ? and \"providerUid\" = ?", Integer.class,
				provider.code(), uid);
	}

	private static String uniqueNickname() {
		return "nick_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
	}

	private static String tokenPath(String provider) {
		return "/" + provider + "/token";
	}

	private static String userInfoPath(String provider) {
		return "/" + provider + "/userinfo";
	}

}
