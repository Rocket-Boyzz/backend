package com.naeilmarket.rocket.common.security;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.config.JwtProperties;
import com.naeilmarket.rocket.common.web.RequestIdFilter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Authorization: Bearer 인증을 실제 필터 체인으로 확인한다. 보호 경로는 테스트 전용 컨트롤러({@code /test/me})다.
 * 정상 accessToken만 통과하고, 나머지는 모두 같은 401 공통 오류 형식으로 막힌다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, JwtAuthenticationApiTests.ProtectedController.class })
@ExtendWith(OutputCaptureExtension.class)
// 잘못된 토큰 목록(@MethodSource)을 주입받은 토큰 서비스로 만들기 위해 인스턴스를 테스트 클래스당 하나로 둔다.
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class JwtAuthenticationApiTests {

	private static final String PROTECTED_PATH = "/test/me";

	private static final JwtProperties OTHER_KEY = new JwtProperties("another-key-0123456789abcdef-0123456789",
			Duration.ofMinutes(30), Duration.ofDays(14), Duration.ofMinutes(10));

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private JwtProperties properties;

	@Autowired
	private AccessDeniedHandler accessDeniedHandler;

	@Test
	@DisplayName("정상 accessToken이면 통과하고 주체에서 계정 ID와 역할을 꺼낼 수 있다")
	void acceptsValidAccessToken() throws Exception {
		UUID accountId = UUID.randomUUID();
		String token = this.tokens.issueAccessToken(accountId, AccountRole.COMPANY);

		this.mvc.perform(get(PROTECTED_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(accountId.toString()))
			.andExpect(jsonPath("$.role").value("COMPANY"));
	}

	@Test
	@DisplayName("토큰이 없으면 401 UNAUTHORIZED 공통 오류 형식이다")
	void rejectsMissingToken() throws Exception {
		assertUnauthorized(this.mvc.perform(get(PROTECTED_PATH)).andReturn());
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidAuthorizationHeaders")
	@DisplayName("만료·서명 불일치·형식 오류·용도(typ) 불일치 토큰은 모두 같은 401 UNAUTHORIZED다")
	void rejectsInvalidTokens(String description, String authorization) throws Exception {
		assertUnauthorized(
				this.mvc.perform(get(PROTECTED_PATH).header(HttpHeaders.AUTHORIZATION, authorization)).andReturn());
	}

	Stream<Arguments> invalidAuthorizationHeaders() {
		UUID accountId = UUID.randomUUID();
		JwtTokenService pastService = new JwtTokenService(this.properties,
				Clock.offset(Clock.systemUTC(), Duration.ofMinutes(-31)));
		String access = this.tokens.issueAccessToken(accountId, AccountRole.COMPANY);
		String[] parts = access.split("\\.");
		String tamperedPayload = parts[0] + "."
				+ this.tokens.issueAccessToken(UUID.randomUUID(), AccountRole.OPERATOR).split("\\.")[1] + "."
				+ parts[2];
		return Stream.of(Arguments.of("만료", "Bearer " + pastService.issueAccessToken(accountId, AccountRole.COMPANY)),
				Arguments.of("다른 키 서명",
						"Bearer " + new JwtTokenService(OTHER_KEY).issueAccessToken(accountId, AccountRole.COMPANY)),
				Arguments.of("내용 변조", "Bearer " + tamperedPayload), Arguments.of("JWT 형식 아님", "Bearer not-a-jwt"),
				Arguments.of("세 부분이지만 깨짐", "Bearer aaa.bbb.ccc"), Arguments.of("Bearer 뒤 값 없음", "Bearer "),
				Arguments.of("refreshToken", "Bearer " + this.tokens.issueRefreshToken(accountId, AccountRole.COMPANY)),
				Arguments.of("가입용 토큰", "Bearer " + this.tokens.issueSignupToken("kakao", "uid-1")),
				Arguments.of("Bearer 아닌 방식", "Basic dXNlcjpwYXNz"));
	}

	@Test
	@DisplayName("공개 경로는 만료되거나 잘못된 토큰을 함께 보내도 막지 않는다")
	void publicPathIgnoresInvalidToken() throws Exception {
		this.mvc.perform(post("/api/v1/auth/logout").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
			.andExpect(status().isNoContent());
		this.mvc.perform(get("/api/v1/hello").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
			.andExpect(status().isOk());
		this.mvc.perform(get("/actuator/health")).andExpect(status().isOk());
	}

	@Test
	@DisplayName("필터 단계의 접근 거부도 403 FORBIDDEN 공통 오류 형식이고 requestId가 같다")
	void accessDeniedUsesCommonFormat() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", PROTECTED_PATH);
		request.addHeader(HttpHeaders.ACCEPT, "text/html");
		request.setAttribute(RequestIdFilter.ATTRIBUTE, "req_test00000001");
		MockHttpServletResponse response = new MockHttpServletResponse();

		this.accessDeniedHandler.handle(request, response, new AccessDeniedException("denied"));

		assertThat(response.getStatus()).isEqualTo(403);
		assertThat(response.getContentType()).startsWith("application/json");
		assertThat(response.getContentAsString()).contains("\"code\":\"FORBIDDEN\"")
			.contains("\"requestId\":\"req_test00000001\"");
	}

	@Test
	@DisplayName("DEBUG 로그를 켜도 토큰 원문은 로그에 남지 않는다")
	void doesNotLogTokens(CapturedOutput output) throws Exception {
		LoggingSystem logging = LoggingSystem.get(getClass().getClassLoader());
		List<String> loggers = List.of("com.naeilmarket.rocket", "org.springframework.security");
		loggers.forEach((name) -> logging.setLogLevel(name, LogLevel.DEBUG));
		try {
			UUID accountId = UUID.randomUUID();
			String valid = this.tokens.issueAccessToken(accountId, AccountRole.COMPANY);
			String refresh = this.tokens.issueRefreshToken(accountId, AccountRole.COMPANY);
			String foreign = new JwtTokenService(OTHER_KEY).issueAccessToken(accountId, AccountRole.COMPANY);

			for (String token : List.of(valid, refresh, foreign)) {
				this.mvc.perform(get(PROTECTED_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
			}

			for (String token : List.of(valid, refresh, foreign)) {
				assertThat(output.getAll()).doesNotContain(token).doesNotContain(token.split("\\.")[2]);
			}
		}
		finally {
			loggers.forEach((name) -> logging.setLogLevel(name, null));
		}
	}

	private static void assertUnauthorized(MvcResult result) throws Exception {
		assertThat(result.getResponse().getStatus()).isEqualTo(401);
		assertThat(result.getResponse().getContentType()).startsWith("application/json");
		String requestId = result.getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(requestId).startsWith("req_");
		String body = result.getResponse().getContentAsString();
		assertThat(body).contains("\"code\":\"UNAUTHORIZED\"")
			.contains("\"message\":\"로그인이 필요합니다.\"")
			.contains("\"requestId\":\"" + requestId + "\"")
			.contains("\"details\":{}");
	}

	@RestController
	static class ProtectedController {

		@GetMapping(PROTECTED_PATH)
		AuthenticatedAccount me(@AuthenticationPrincipal AuthenticatedAccount account) {
			return account;
		}

	}

}
