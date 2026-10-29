package com.naeilmarket.rocket.operator.controller;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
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
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.common.security.PasswordHasher;

import static com.naeilmarket.rocket.support.RefreshCookieAssertions.assertNoCookieSet;
import static com.naeilmarket.rocket.support.RefreshCookieAssertions.assertRefreshCookieIssued;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * POST /api/v1/operators/login을 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 * 운영자 계정 생성 방식은 정해지지 않아 테스트가 직접 넣는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class OperatorLoginApiTests {

	private static final String PASSWORD = "op3rator-pass!";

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
	@DisplayName("로그인하면 200과 accessToken·tokenType·operator(id·loginId)를 돌려주고 refreshToken은 쿠키로 준다")
	void loginReturnsTokensAndOperator() throws Exception {
		TestOperator operator = insertOperator();
		Instant before = Instant.now().minusSeconds(1);

		MvcResult result = login(operator.loginId(), PASSWORD).andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(3))
			.andExpect(jsonPath("$.accessToken").isString())
			.andExpect(jsonPath("$.tokenType").value("Bearer"))
			.andExpect(jsonPath("$.operator.length()").value(2))
			.andExpect(jsonPath("$.operator.id").value(operator.id().toString()))
			.andExpect(jsonPath("$.operator.loginId").value(operator.loginId()))
			.andReturn();

		String accessToken = JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken");
		assertThat(this.tokens.accessTokenDecoder().decode(accessToken).getClaimAsString("role"))
			.isEqualTo("operator");
		String refreshToken = assertRefreshCookieIssued(result.getResponse());
		assertThat(this.tokens.verifyRefreshToken(refreshToken))
			.hasValueSatisfying((account) -> assertThat(account.role()).isEqualTo(AccountRole.OPERATOR));

		Timestamp lastLoginAt = this.jdbc.queryForObject("select \"lastLoginAt\" from operator where id = ?",
				Timestamp.class, operator.id());
		assertThat(lastLoginAt).isNotNull();
		assertThat(lastLoginAt.toInstant()).isAfter(before);
	}

	@Test
	@DisplayName("틀린 비밀번호와 없는 아이디는 같은 401 INVALID_CREDENTIALS다")
	void wrongPasswordAndUnknownIdLookTheSame(CapturedOutput output) throws Exception {
		TestOperator operator = insertOperator();

		MvcResult wrongPassword = login(operator.loginId(), "wrong-password").andReturn();
		MvcResult unknownId = login("no_such_" + randomHex(8), PASSWORD).andReturn();

		for (MvcResult result : new MvcResult[] { wrongPassword, unknownId }) {
			assertThat(result.getResponse().getStatus()).isEqualTo(401);
			assertNoCookieSet(result.getResponse());
			assertThat(result.getResponse().getContentAsString()).doesNotContain(PASSWORD, "wrong-password");
		}
		assertThat(errorWithoutRequestId(wrongPassword)).isEqualTo(errorWithoutRequestId(unknownId))
			.containsEntry("code", "INVALID_CREDENTIALS");
		assertThat(output.getAll()).doesNotContain(PASSWORD, "wrong-password");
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
		TestOperator operator = insertOperator();
		AtomicReference<Boolean> transactionActive = new AtomicReference<>();
		doAnswer((invocation) -> {
			transactionActive.set(TransactionSynchronizationManager.isActualTransactionActive());
			return invocation.callRealMethod();
		}).when(this.passwordHasher).matchesOrDummy(anyString(), anyString());

		login(operator.loginId(), PASSWORD).andExpect(status().isOk());

		assertThat(transactionActive.get()).isFalse();
	}

	@Test
	@DisplayName("틀린 비밀번호는 lastLoginAt을 바꾸지 않는다")
	void failedLoginKeepsLastLoginAt() throws Exception {
		TestOperator operator = insertOperator();

		login(operator.loginId(), "wrong-password").andExpect(status().isUnauthorized());

		assertThat(this.jdbc.queryForObject("select \"lastLoginAt\" from operator where id = ?", Timestamp.class,
				operator.id()))
			.isNull();
	}

	@ParameterizedTest
	@CsvSource(value = { "NULL,op3rator-pass!", "'',op3rator-pass!", "op_admin,NULL", "op_admin,''" },
			nullValues = "NULL")
	@DisplayName("아이디나 비밀번호가 비면 401 INVALID_CREDENTIALS다")
	void rejectsBlankInput(String loginId, String password) throws Exception {
		login(loginId, password).andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));
	}

	@Test
	@DisplayName("응답과 로그에 비밀번호와 토큰 원문이 남지 않는다")
	void doesNotExposeSecrets(CapturedOutput output) throws Exception {
		TestOperator operator = insertOperator();

		MvcResult success = login(operator.loginId(), PASSWORD).andExpect(status().isOk()).andReturn();
		MvcResult failure = login(operator.loginId(), "wrong-password").andReturn();

		String refreshToken = assertRefreshCookieIssued(success.getResponse());
		String accessToken = JsonPath.read(success.getResponse().getContentAsString(), "$.accessToken");
		for (String text : new String[] { success.getResponse().getContentAsString(),
				failure.getResponse().getContentAsString(), output.getAll() }) {
			assertThat(text).doesNotContain(PASSWORD, "wrong-password", refreshToken);
		}
		assertThat(output.getAll()).doesNotContain(accessToken);
	}

	private Map<String, Object> errorWithoutRequestId(MvcResult result) throws Exception {
		Map<String, Object> error = JsonPath.read(result.getResponse().getContentAsString(), "$.error");
		error.remove("requestId");
		return error;
	}

	private TestOperator insertOperator() {
		String loginId = "op_" + randomHex(12);
		UUID id = this.jdbc.queryForObject("""
				insert into operator ("loginId", "passwordHash") values (?, ?) returning id
				""", UUID.class, loginId, this.passwordEncoder.encode(PASSWORD));
		return new TestOperator(id, loginId);
	}

	private ResultActions login(String loginId, String password) throws Exception {
		String body = "{\"loginId\":%s,\"password\":%s}".formatted(json(loginId), json(password));
		return this.mvc.perform(post("/api/v1/operators/login").contentType(MediaType.APPLICATION_JSON).content(body));
	}

	// 테스트 값에는 따옴표·역슬래시가 없다.
	private static String json(String value) {
		return (value != null) ? "\"" + value + "\"" : "null";
	}

	private static String randomHex(int length) {
		return UUID.randomUUID().toString().replace("-", "").substring(0, length);
	}

	private record TestOperator(UUID id, String loginId) {
	}

}
