package com.naeilmarket.rocket.common.web;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import jakarta.servlet.http.Cookie;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.config.JwtProperties;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.support.BizRegNos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * ROC-106 요청·오류 로그. 실제 필터 체인과 로그 출력(콘솔)을 그대로 잡아 확인한다.
 *
 * <ul>
 * <li>요청마다 접근 로그 한 줄(메서드·쿼리스트링을 뺀 경로·상태·처리 시간 ms·오류 code)이 응답 헤더와 같은 requestId로 남는다.</li>
 * <li>4xx는 WARN, 5xx는 ERROR로 code와 원인을 남겨 requestId로 원인 로그를 찾을 수 있다.</li>
 * <li>비밀번호·사업자등록번호 원문·토큰은 어떤 로그 줄에도 남지 않는다. 기본 레벨에 더해 이 저장소·Spring Security DEBUG와
 * Spring Web TRACE를 켠 상태까지 확인한다. Hibernate 바인딩 값 TRACE({@code org.hibernate.orm.jdbc.bind})는 SQL 파라미터 원문을
 * 그대로 찍으므로 확인 대상에서 빼고 운영에서 켜지 않는다(docs/adr/2026-11-02-request-error-logging.md).</li>
 * </ul>
 * TC 시나리오 없음: ROC-106 — 요청·오류 로그 형식과 민감값 제외.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, RequestLoggingApiTests.FailingController.class })
@ExtendWith(OutputCaptureExtension.class)
class RequestLoggingApiTests {

	private static final String FAILING_PATH = "/test/request-logging/fail";

	private static final String UPLOAD_FAILED_PATH = "/test/request-logging/upload-failed";

	private static final String BAD_GATEWAY_PATH = "/test/request-logging/bad-gateway";

	/** 접근 로그 로거 이름(AccessLogFilter). 구현 상수가 아니라 결정 문서의 이름으로 고정한다. */
	private static final String ACCESS_LOGGER = "access";

	private static final String FAILURE_CAUSE = "request-logging-failure-cause";

	private static final JwtProperties OTHER_KEY = new JwtProperties("another-key-0123456789abcdef-0123456789",
			Duration.ofMinutes(30), Duration.ofDays(14), Duration.ofMinutes(10));

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private JwtProperties properties;

	@Test
	@DisplayName("ROC-106 정상 요청은 접근 로그 한 줄(메서드·경로·200·ms)을 응답 헤더와 같은 requestId로 남긴다")
	void logsOneAccessLineForSuccessfulRequest(CapturedOutput output) throws Exception {
		MvcResult result = this.mvc.perform(get("/api/v1/hello").param("name", "Gildong")).andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(200);
		String requestId = requestId(result);
		List<String> accessLines = accessLines(output, requestId);
		assertThat(accessLines).hasSize(1);
		assertThat(accessLines.get(0)).contains(" INFO [" + requestId + "]")
			.containsPattern(Pattern.compile(" : GET /api/v1/hello 200 \\d+ms$"));
	}

	@Test
	@DisplayName("ROC-106 접근 로그에 쿼리스트링(이름·값)을 남기지 않는다")
	void doesNotLogQueryString(CapturedOutput output) throws Exception {
		String value = "qs" + randomHex(12);

		MvcResult result = this.mvc.perform(get("/api/v1/hello?name=" + value + "&token=" + value)).andReturn();

		assertThat(accessLines(output, requestId(result))).hasSize(1);
		assertThat(output.getAll()).doesNotContain(value).doesNotContain("token=").doesNotContain("?name");
	}

	@Test
	@DisplayName("ROC-106 4xx 업무 오류는 WARN에 code와 원인을, 접근 로그에 code를 같은 requestId로 남긴다")
	void logsClientErrorWithCode(CapturedOutput output) throws Exception {
		String token = this.tokens.issueAccessToken(UUID.randomUUID(), AccountRole.CONSUMER);
		String productId = UUID.randomUUID().toString();

		MvcResult result = this.mvc
			.perform(get("/api/v1/products/{id}", productId).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
			.andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(404);
		String requestId = requestId(result);
		assertThat(linesWith(output, requestId)).anySatisfy((line) -> assertThat(line)
			.contains(" WARN [" + requestId + "]")
			.contains("code=PRODUCT_NOT_FOUND")
			.contains("상품을 찾을 수 없습니다."));
		assertThat(accessLines(output, requestId)).singleElement()
			.satisfies((line) -> assertThat(line).containsPattern(
					Pattern.compile(" : GET /api/v1/products/" + productId + " 404 \\d+ms code=PRODUCT_NOT_FOUND$")));
	}

	@Test
	@DisplayName("ROC-106 검증 오류는 오류가 난 필드 이름만 남기고 입력 값은 남기지 않는다")
	void logsValidationFieldNamesOnly(CapturedOutput output) throws Exception {
		String value = "v" + randomHex(30);

		MvcResult result = this.mvc
			.perform(post("/api/v1/hello").contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"" + value + "\"}"))
			.andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(400);
		String requestId = requestId(result);
		assertThat(linesWith(output, requestId)).anySatisfy((line) -> assertThat(line)
			.contains(" WARN [" + requestId + "]")
			.contains("code=INVALID_INPUT")
			.contains("name"));
		assertThat(accessLines(output, requestId)).singleElement()
			.satisfies((line) -> assertThat(line).endsWith(" 400 " + durationOf(line) + "ms code=INVALID_INPUT"));
		assertThat(output.getAll()).doesNotContain(value);
	}

	@Test
	@DisplayName("ROC-106 Security 단계 401(토큰 없음)도 접근 로그에 상태와 code를 남긴다")
	void logsUnauthorizedFromSecurity(CapturedOutput output) throws Exception {
		MvcResult result = this.mvc.perform(get("/api/v1/products")).andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(401);
		assertWarn(output, requestId(result), "UNAUTHORIZED");
		assertThat(accessLines(output, requestId(result))).singleElement()
			.satisfies((line) -> assertThat(line)
				.containsPattern(Pattern.compile(" : GET /api/v1/products 401 \\d+ms code=UNAUTHORIZED$")));
	}

	@Test
	@DisplayName("ROC-106 Security 단계 403(역할 다름)도 접근 로그에 상태와 code를 남긴다")
	void logsForbiddenFromSecurity(CapturedOutput output) throws Exception {
		String companyToken = this.tokens.issueAccessToken(UUID.randomUUID(), AccountRole.COMPANY);

		MvcResult products = this.mvc
			.perform(get("/api/v1/products").header(HttpHeaders.AUTHORIZATION, "Bearer " + companyToken))
			.andReturn();
		MvcResult orders = this.mvc
			.perform(get("/api/v1/virtual-orders").header(HttpHeaders.AUTHORIZATION, "Bearer " + companyToken))
			.andReturn();

		assertThat(products.getResponse().getStatus()).isEqualTo(403);
		assertWarn(output, requestId(products), "FORBIDDEN");
		assertThat(accessLines(output, requestId(products))).singleElement()
			.satisfies((line) -> assertThat(line)
				.containsPattern(Pattern.compile(" : GET /api/v1/products 403 \\d+ms code=FORBIDDEN$")));
		assertThat(orders.getResponse().getStatus()).isEqualTo(403);
		assertWarn(output, requestId(orders), "CONSUMER_ONLY");
		assertThat(accessLines(output, requestId(orders))).singleElement()
			.satisfies((line) -> assertThat(line)
				.containsPattern(Pattern.compile(" : GET /api/v1/virtual-orders 403 \\d+ms code=CONSUMER_ONLY$")));
	}

	@Test
	@DisplayName("ROC-106 처리하지 못한 예외(500)는 ERROR에 code=INTERNAL_ERROR와 스택을, 접근 로그에 code를 남긴다")
	void logsServerErrorWithCodeAndStack(CapturedOutput output) throws Exception {
		String token = this.tokens.issueAccessToken(UUID.randomUUID(), AccountRole.COMPANY);

		MvcResult result = this.mvc.perform(get(FAILING_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
			.andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(500);
		String requestId = requestId(result);
		assertThat(linesWith(output, requestId)).anySatisfy((line) -> assertThat(line)
			.contains("ERROR [" + requestId + "]")
			.contains("code=INTERNAL_ERROR"));
		// 스택은 ERROR 줄 다음 줄들에 이어진다.
		assertThat(output.getAll()).contains("java.lang.IllegalStateException: " + FAILURE_CAUSE);
		assertThat(accessLines(output, requestId)).singleElement()
			.satisfies((line) -> assertThat(line)
				.containsPattern(Pattern.compile(" : GET " + FAILING_PATH + " 500 \\d+ms code=INTERNAL_ERROR$")));
	}

	@Test
	@DisplayName("ROC-106 없는 경로(404 NoResourceFound)는 WARN에 NOT_FOUND를, 접근 로그에 code를 같은 requestId로 남긴다")
	void logsNoResourceFound(CapturedOutput output) throws Exception {
		MvcResult result = this.mvc.perform(get("/api/v1/no-such-path").header(HttpHeaders.AUTHORIZATION, bearer()))
			.andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(404);
		String requestId = requestId(result);
		assertWarn(output, requestId, "NOT_FOUND", "reason=NoResourceFoundException");
		assertThat(accessLines(output, requestId)).singleElement()
			.satisfies((line) -> assertThat(line)
				.containsPattern(Pattern.compile(" : GET /api/v1/no-such-path 404 \\d+ms code=NOT_FOUND$")));
	}

	@Test
	@DisplayName("ROC-106 지원하지 않는 메서드(405)는 WARN에 METHOD_NOT_ALLOWED를, 접근 로그에 code를 같은 requestId로 남긴다")
	void logsMethodNotAllowed(CapturedOutput output) throws Exception {
		MvcResult result = this.mvc.perform(delete("/api/v1/hello")).andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(405);
		String requestId = requestId(result);
		assertWarn(output, requestId, "METHOD_NOT_ALLOWED", "reason=HttpRequestMethodNotSupportedException");
		assertThat(accessLines(output, requestId)).singleElement()
			.satisfies((line) -> assertThat(line)
				.containsPattern(Pattern.compile(" : DELETE /api/v1/hello 405 \\d+ms code=METHOD_NOT_ALLOWED$")));
	}

	@Test
	@DisplayName("ROC-106 5xx 업무 오류(UPLOAD_FAILED)는 WARN이 아니라 ERROR와 스택을 같은 requestId로 남긴다")
	void logsServerBusinessErrorAsError(CapturedOutput output) throws Exception {
		MvcResult result = this.mvc.perform(get(UPLOAD_FAILED_PATH).header(HttpHeaders.AUTHORIZATION, bearer()))
			.andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(502);
		String requestId = requestId(result);
		assertThat(linesWith(output, requestId)).anySatisfy((line) -> assertThat(line)
			.contains("ERROR [" + requestId + "]")
			.contains("code=UPLOAD_FAILED"));
		assertThat(linesWith(output, requestId)).noneSatisfy((line) -> assertThat(line).contains(" WARN ["));
		assertThat(output.getAll()).contains(BusinessException.class.getName() + ": ");
		assertThat(accessLines(output, requestId)).singleElement()
			.satisfies((line) -> assertThat(line).containsPattern(
					Pattern.compile(" : GET " + UPLOAD_FAILED_PATH + " 502 \\d+ms code=UPLOAD_FAILED$")));
	}

	@Test
	@DisplayName("ROC-106 상태를 가진 Spring 예외가 5xx면 WARN 없이 ERROR와 스택을 남기고 500 INTERNAL_ERROR로 응답한다")
	void springServerStatusIsInternalError(CapturedOutput output) throws Exception {
		MvcResult result = this.mvc.perform(get(BAD_GATEWAY_PATH).header(HttpHeaders.AUTHORIZATION, bearer()))
			.andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(500);
		String requestId = requestId(result);
		assertThat(result.getResponse().getContentAsString()).contains("\"code\":\"INTERNAL_ERROR\"");
		assertThat(linesWith(output, requestId)).anySatisfy((line) -> assertThat(line)
			.contains("ERROR [" + requestId + "]")
			.contains("code=INTERNAL_ERROR"));
		assertThat(linesWith(output, requestId)).noneSatisfy((line) -> assertThat(line).contains(" WARN ["));
		assertThat(output.getAll()).contains(ResponseStatusException.class.getName());
		assertThat(accessLines(output, requestId)).singleElement()
			.satisfies((line) -> assertThat(line).containsPattern(
					Pattern.compile(" : GET " + BAD_GATEWAY_PATH + " 500 \\d+ms code=INTERNAL_ERROR$")));
	}

	@Test
	@DisplayName("ROC-106 /actuator 상태 확인 요청의 접근 로그는 INFO가 아니라 DEBUG로 남긴다")
	void logsActuatorRequestsAtDebug(CapturedOutput output) throws Exception {
		MvcResult quiet = this.mvc.perform(get("/actuator/health")).andReturn();

		assertThat(quiet.getResponse().getStatus()).isEqualTo(200);
		assertThat(accessLines(output, requestId(quiet))).isEmpty();

		LoggingSystem logging = LoggingSystem.get(getClass().getClassLoader());
		logging.setLogLevel(ACCESS_LOGGER, LogLevel.DEBUG);
		try {
			MvcResult verbose = this.mvc.perform(get("/actuator/health")).andReturn();
			String requestId = requestId(verbose);
			assertThat(accessLines(output, requestId)).singleElement()
				.satisfies((line) -> assertThat(line).contains("DEBUG [" + requestId + "]")
					.containsPattern(Pattern.compile(" : GET /actuator/health 200 \\d+ms$")));
		}
		finally {
			logging.setLogLevel(ACCESS_LOGGER, null);
		}
	}

	@Test
	@DisplayName("ROC-106 가입·로그인·갱신·잘못된 토큰 요청에서 비밀번호·사업자등록번호 원문·토큰이 어떤 로그에도 남지 않는다"
			+ "(이 저장소·Spring Security DEBUG, Spring Web TRACE 포함)")
	void doesNotLogSecrets(CapturedOutput output) throws Exception {
		LoggingSystem logging = LoggingSystem.get(getClass().getClassLoader());
		List<String> debugLoggers = List.of("com.naeilmarket.rocket", "org.springframework.security", ACCESS_LOGGER);
		// Spring Web TRACE는 요청·응답 본문 객체(DTO toString)를 줄이지 않고 찍는다.
		List<String> traceLoggers = List.of("org.springframework.web");
		debugLoggers.forEach((name) -> logging.setLogLevel(name, LogLevel.DEBUG));
		traceLoggers.forEach((name) -> logging.setLogLevel(name, LogLevel.TRACE));
		try {
			String password = "Pw-" + randomHex(16);
			String wrongPassword = "Wrong-" + randomHex(16);
			String bizRegNo = BizRegNos.unique();
			String otherBizRegNo = BizRegNos.unique();
			String loginId = "co_" + randomHex(12);

			// 기업 가입(하이픈 있는 번호), 같은 번호로 하이픈 없이 다시 가입(409), 짧은 비밀번호 가입(400)
			assertThat(signUp(BizRegNos.hyphenated(bizRegNo), loginId, password).getResponse().getStatus())
				.isEqualTo(201);
			assertThat(signUp(bizRegNo, "co_" + randomHex(12), password).getResponse().getStatus()).isEqualTo(409);
			assertThat(signUp(otherBizRegNo, "co_" + randomHex(12), "short").getResponse().getStatus())
				.isEqualTo(400);
			assertThat(bizNoCheck(BizRegNos.hyphenated(bizRegNo)).getResponse().getStatus()).isEqualTo(409);

			// 로그인 성공·실패, 받은 accessToken으로 API 호출, refreshToken 쿠키로 갱신
			MvcResult login = login(loginId, password);
			assertThat(login.getResponse().getStatus()).isEqualTo(200);
			assertThat(login(loginId, wrongPassword).getResponse().getStatus()).isEqualTo(401);
			String accessToken = JsonPath.read(login.getResponse().getContentAsString(), "$.accessToken");
			String refreshToken = refreshCookie(login);
			this.mvc.perform(get("/api/v1/product-drafts").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
			this.mvc.perform(post("/api/v1/auth/refresh").cookie(new Cookie("refreshToken", refreshToken)));

			// 잘못된 토큰: 형식 오류, 다른 키로 서명, 만료, 서명 변조, refresh 쿠키 자리의 형식 오류
			UUID accountId = UUID.randomUUID();
			String malformed = "not-a-jwt-" + randomHex(24);
			String foreign = new JwtTokenService(OTHER_KEY).issueAccessToken(accountId, AccountRole.COMPANY);
			String expired = new JwtTokenService(this.properties,
					Clock.fixed(Instant.now().minus(Duration.ofDays(1)), ZoneOffset.UTC))
				.issueAccessToken(accountId, AccountRole.COMPANY);
			String tampered = accessToken.substring(0, accessToken.lastIndexOf('.') + 1) + "x" + randomHex(42);
			List<String> invalidTokens = List.of(malformed, foreign, expired, tampered);
			for (String token : invalidTokens) {
				this.mvc.perform(get("/api/v1/product-drafts").header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
			}
			String malformedRefresh = "bad-refresh-" + randomHex(24);
			this.mvc.perform(post("/api/v1/auth/refresh").cookie(new Cookie("refreshToken", malformedRefresh)));

			String all = output.getAll();
			// Spring Web TRACE가 실제로 켜져 본문 객체를 찍었는지 확인한다.
			assertThat(all).contains("CompanySignupRequest[").contains("CompanyAuthResponse[");
			assertThat(all).contains(" : POST /api/v1/companies 201 ")
				.contains(" : POST /api/v1/companies/login 401 ")
				.contains(" : GET /api/v1/product-drafts 401 ");
			assertThat(all).doesNotContain(password, wrongPassword, "short\"")
				.doesNotContain(bizRegNo, BizRegNos.hyphenated(bizRegNo))
				.doesNotContain(otherBizRegNo, BizRegNos.hyphenated(otherBizRegNo))
				.doesNotContain(malformedRefresh);
			for (String token : concat(List.of(accessToken, refreshToken), invalidTokens)) {
				assertThat(all).doesNotContain(token);
				String[] parts = token.split("[.]");
				// 서명 부분과 클레임(payload) 부분도 남지 않는다.
				assertThat(all).doesNotContain(parts[parts.length - 1]);
				if (parts.length == 3) {
					assertThat(all).doesNotContain(parts[1]);
				}
			}
		}
		finally {
			Stream.concat(debugLoggers.stream(), traceLoggers.stream())
				.forEach((name) -> logging.setLogLevel(name, null));
		}
	}

	private String bearer() {
		return "Bearer " + this.tokens.issueAccessToken(UUID.randomUUID(), AccountRole.COMPANY);
	}

	private static void assertWarn(CapturedOutput output, String requestId, String code, String... reasons) {
		assertThat(linesWith(output, requestId)).anySatisfy((line) -> {
			assertThat(line).contains(" WARN [" + requestId + "]")
				.contains("GlobalExceptionHandler")
				.contains("code=" + code + " ");
			for (String reason : reasons) {
				assertThat(line).contains(reason);
			}
		});
	}

	private MvcResult signUp(String bizRegNo, String loginId, String password) throws Exception {
		String body = """
				{"name":"가온식품","bizRegNo":"%s","loginId":"%s","password":"%s","passwordConfirm":"%s"}
				""".formatted(bizRegNo, loginId, password, password);
		return this.mvc.perform(post("/api/v1/companies").contentType(MediaType.APPLICATION_JSON).content(body))
			.andReturn();
	}

	private MvcResult bizNoCheck(String bizRegNo) throws Exception {
		String body = "{\"name\":\"가온식품\",\"bizRegNo\":\"%s\"}".formatted(bizRegNo);
		return this.mvc
			.perform(post("/api/v1/companies/bizno-check").contentType(MediaType.APPLICATION_JSON).content(body))
			.andReturn();
	}

	private MvcResult login(String loginId, String password) throws Exception {
		String body = "{\"loginId\":\"%s\",\"password\":\"%s\"}".formatted(loginId, password);
		return this.mvc
			.perform(post("/api/v1/companies/login").contentType(MediaType.APPLICATION_JSON).content(body))
			.andReturn();
	}

	private static String refreshCookie(MvcResult result) {
		String header = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
		assertThat(header).startsWith("refreshToken=");
		return header.substring("refreshToken=".length(), header.indexOf(';'));
	}

	private static String requestId(MvcResult result) {
		String requestId = result.getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(requestId).startsWith("req_");
		return requestId;
	}

	private static List<String> linesWith(CapturedOutput output, String requestId) {
		return output.getAll().lines().filter((line) -> line.contains("[" + requestId + "]")).toList();
	}

	/**
	 * requestId가 붙은 줄 중 접근 로그(로거 이름 access) 줄.
	 */
	private static List<String> accessLines(CapturedOutput output, String requestId) {
		Pattern accessLogger = Pattern.compile("\\saccess\\s+: ");
		return linesWith(output, requestId).stream().filter((line) -> accessLogger.matcher(line).find()).toList();
	}

	private static String durationOf(String accessLine) {
		Matcher matcher = Pattern.compile(" (\\d+)ms").matcher(accessLine);
		assertThat(matcher.find()).isTrue();
		return matcher.group(1);
	}

	private static List<String> concat(List<String> first, List<String> second) {
		return Stream.concat(first.stream(), second.stream()).toList();
	}

	private static String randomHex(int length) {
		StringBuilder hex = new StringBuilder();
		while (hex.length() < length) {
			hex.append(UUID.randomUUID().toString().replace("-", ""));
		}
		return hex.substring(0, length);
	}

	@RestController
	static class FailingController {

		@GetMapping(FAILING_PATH)
		void fail() {
			throw new IllegalStateException(FAILURE_CAUSE);
		}

		@GetMapping(UPLOAD_FAILED_PATH)
		void uploadFailed() {
			throw new BusinessException(ErrorCode.UPLOAD_FAILED);
		}

		@GetMapping(BAD_GATEWAY_PATH)
		void badGateway() {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "upstream-detail");
		}

	}

}
