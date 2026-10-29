package com.naeilmarket.rocket.company.controller;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.common.security.PasswordHasher;
import com.naeilmarket.rocket.common.web.RequestIdFilter;

import static com.naeilmarket.rocket.support.RefreshCookieAssertions.assertNoCookieSet;
import static com.naeilmarket.rocket.support.RefreshCookieAssertions.assertRefreshCookieIssued;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * POST /api/v1/companies/login을 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 * 기업 계정은 테스트마다 새 아이디·사업자등록번호로 직접 넣는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class CompanyLoginApiTests {

	private static final String PASSWORD = "s3cret-pass!";

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private PasswordEncoder passwordEncoder;

	@Autowired
	private JwtTokenService tokens;

	@MockitoSpyBean
	private PasswordHasher passwordHasher;

	@Test
	@DisplayName("로그인하면 200과 accessToken·tokenType·company를 돌려주고 refreshToken은 쿠키로만 준다")
	void loginReturnsTokensAndCompany() throws Exception {
		TestCompany company = insertCompany("active");

		MvcResult result = login(company.loginId(), PASSWORD).andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(3))
			.andExpect(jsonPath("$.accessToken").isString())
			.andExpect(jsonPath("$.tokenType").value("Bearer"))
			.andExpect(jsonPath("$.company.length()").value(3))
			.andExpect(jsonPath("$.company.id").value(company.id().toString()))
			.andExpect(jsonPath("$.company.name").value("가온식품"))
			.andExpect(jsonPath("$.company.maskedBizRegNo")
				.value(company.bizRegNo().substring(0, 3) + "-" + company.bizRegNo().substring(3, 5) + "-*****"))
			.andReturn();

		String accessToken = JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken");
		assertThat(this.tokens.accessTokenDecoder().decode(accessToken).getSubject())
			.isEqualTo(company.id().toString());
		String refreshToken = assertRefreshCookieIssued(result.getResponse());
		assertThat(this.tokens.verifyRefreshToken(refreshToken)).hasValueSatisfying((account) -> {
			assertThat(account.id()).isEqualTo(company.id());
			assertThat(account.role()).isEqualTo(AccountRole.COMPANY);
		});
		assertThat(result.getResponse().getContentAsString()).doesNotContain(refreshToken);
	}

	@Test
	@DisplayName("로그인에 성공하면 lastLoginAt을 갱신한다")
	void updatesLastLoginAt() throws Exception {
		TestCompany company = insertCompany("active");
		Instant before = Instant.now().minusSeconds(1);

		login(company.loginId(), PASSWORD).andExpect(status().isOk());

		Timestamp lastLoginAt = this.jdbc.queryForObject("select \"lastLoginAt\" from company where id = ?",
				Timestamp.class, company.id());
		assertThat(lastLoginAt).isNotNull();
		assertThat(lastLoginAt.toInstant()).isAfter(before);
	}

	@Test
	@DisplayName("틀린 비밀번호와 없는 아이디는 같은 401 INVALID_CREDENTIALS이고 쿠키·lastLoginAt이 없다")
	void wrongPasswordAndUnknownIdLookTheSame() throws Exception {
		TestCompany company = insertCompany("active");

		MvcResult wrongPassword = login(company.loginId(), "wrong-password").andReturn();
		MvcResult unknownId = login("no_such_" + randomHex(8), PASSWORD).andReturn();

		for (MvcResult result : new MvcResult[] { wrongPassword, unknownId }) {
			assertThat(result.getResponse().getStatus()).isEqualTo(401);
			assertNoCookieSet(result.getResponse());
		}
		assertThat(errorWithoutRequestId(wrongPassword)).isEqualTo(errorWithoutRequestId(unknownId))
			.containsEntry("code", "INVALID_CREDENTIALS");
		assertThat(this.jdbc.queryForObject("select \"lastLoginAt\" from company where id = ?", Timestamp.class,
				company.id()))
			.isNull();
	}

	@Test
	@DisplayName("없는 아이디도 더미 해시와 비교한다(응답 시간으로 아이디 존재가 드러나지 않게)")
	void unknownIdStillComparesHash() throws Exception {
		login("no_such_" + randomHex(8), PASSWORD).andExpect(status().isUnauthorized());

		verify(this.passwordHasher).matchesOrDummy(anyString(), isNull());
	}

	@Test
	@DisplayName("비밀번호 비교는 DB 트랜잭션 밖에서 한다")
	void comparesPasswordOutsideTransaction() throws Exception {
		TestCompany company = insertCompany("active");
		AtomicReference<Boolean> transactionActive = new AtomicReference<>();
		doAnswer((invocation) -> {
			transactionActive.set(TransactionSynchronizationManager.isActualTransactionActive());
			return invocation.callRealMethod();
		}).when(this.passwordHasher).matchesOrDummy(anyString(), anyString());

		login(company.loginId(), PASSWORD).andExpect(status().isOk());

		assertThat(transactionActive.get()).isFalse();
	}

	@Test
	@DisplayName("정지된 기업이 맞는 비밀번호로 로그인하면 403 ACCOUNT_SUSPENDED이고 lastLoginAt은 그대로다")
	void suspendedWithCorrectPassword() throws Exception {
		TestCompany company = insertCompany("suspended");

		MvcResult result = login(company.loginId(), PASSWORD).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.error.code").value("ACCOUNT_SUSPENDED"))
			.andReturn();

		assertNoCookieSet(result.getResponse());
		assertThat(this.jdbc.queryForObject("select \"lastLoginAt\" from company where id = ?", Timestamp.class,
				company.id()))
			.isNull();
	}

	@Test
	@DisplayName("정지된 기업이라도 비밀번호가 틀리면 정지 여부를 알리지 않고 401 INVALID_CREDENTIALS다")
	void suspendedWithWrongPassword() throws Exception {
		TestCompany company = insertCompany("suspended");

		login(company.loginId(), "wrong-password").andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));
	}

	@Test
	@DisplayName("해시 계산 대기 상한을 넘으면 429 TOO_MANY_REQUESTS 공통 오류 형식이다")
	void hashWaitLimitReturnsTooManyRequests() throws Exception {
		TestCompany company = insertCompany("active");
		doThrow(new BusinessException(ErrorCode.TOO_MANY_REQUESTS)).when(this.passwordHasher)
			.matchesOrDummy(anyString(), anyString());

		MvcResult result = login(company.loginId(), PASSWORD).andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.error.code").value("TOO_MANY_REQUESTS"))
			.andExpect(jsonPath("$.error.message").value("요청이 많아 잠시 후 다시 시도해 주세요."))
			.andExpect(jsonPath("$.error.details").isMap())
			.andReturn();

		assertThat(result.getResponse().getContentType()).startsWith("application/json");
		String requestId = result.getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(requestId).startsWith("req_");
		assertThat(JsonPath.<String>read(result.getResponse().getContentAsString(), "$.error.requestId"))
			.isEqualTo(requestId);
		assertNoCookieSet(result.getResponse());
	}

	@ParameterizedTest
	@CsvSource(value = { "NULL,s3cret-pass!", "'',s3cret-pass!", "gaon_food,NULL", "gaon_food,''" },
			nullValues = "NULL")
	@DisplayName("아이디나 비밀번호가 비면 401 INVALID_CREDENTIALS다")
	void rejectsBlankInput(String loginId, String password) throws Exception {
		login(loginId, password).andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));
	}

	@Test
	@DisplayName("사업자등록번호로는 로그인할 수 없다")
	void bizRegNoIsNotLoginId() throws Exception {
		TestCompany company = insertCompany("active");

		login(company.bizRegNo(), PASSWORD).andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));
	}

	@Test
	@DisplayName("응답과 로그에 비밀번호·사업자등록번호 원문과 refreshToken 원문이 남지 않는다")
	void doesNotExposeSecrets(CapturedOutput output) throws Exception {
		TestCompany company = insertCompany("active");

		MvcResult success = login(company.loginId(), PASSWORD).andExpect(status().isOk()).andReturn();
		MvcResult failure = login(company.loginId(), "wrong-password").andReturn();

		String refreshToken = assertRefreshCookieIssued(success.getResponse());
		for (String text : new String[] { success.getResponse().getContentAsString(),
				failure.getResponse().getContentAsString(), output.getAll() }) {
			assertThat(text).doesNotContain(PASSWORD, "wrong-password", company.bizRegNo(), refreshToken);
		}
		String accessToken = JsonPath.read(success.getResponse().getContentAsString(), "$.accessToken");
		assertThat(output.getAll()).doesNotContain(accessToken);
	}

	private Map<String, Object> errorWithoutRequestId(MvcResult result) throws Exception {
		Map<String, Object> error = JsonPath.read(result.getResponse().getContentAsString(), "$.error");
		error.remove("requestId");
		return error;
	}

	private TestCompany insertCompany(String status) {
		String loginId = "co_" + randomHex(12);
		String bizRegNo = String.valueOf(ThreadLocalRandom.current().nextLong(1_000_000_000L, 10_000_000_000L));
		UUID id = this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash", status)
				values ('가온식품', ?, ?, ?, ?) returning id
				""", UUID.class, bizRegNo, loginId, this.passwordEncoder.encode(PASSWORD), status);
		return new TestCompany(id, loginId, bizRegNo);
	}

	private ResultActions login(String loginId, String password) throws Exception {
		String body = "{\"loginId\":%s,\"password\":%s}".formatted(json(loginId), json(password));
		return this.mvc.perform(post("/api/v1/companies/login").contentType(MediaType.APPLICATION_JSON).content(body));
	}

	// 테스트 값에는 따옴표·역슬래시가 없다.
	private static String json(String value) {
		return (value != null) ? "\"" + value + "\"" : "null";
	}

	private static String randomHex(int length) {
		return UUID.randomUUID().toString().replace("-", "").substring(0, length);
	}

	private record TestCompany(UUID id, String loginId, String bizRegNo) {
	}

}
