package com.naeilmarket.rocket.operator;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;

import static com.naeilmarket.rocket.support.RefreshCookieAssertions.assertNoCookieSet;
import static com.naeilmarket.rocket.support.RefreshCookieAssertions.assertRefreshCookieIssued;
import static org.assertj.core.api.Assertions.assertThat;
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
		String body = "{\"loginId\":\"%s\",\"password\":\"%s\"}".formatted(loginId, password);
		return this.mvc.perform(post("/api/v1/operators/login").contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private static String randomHex(int length) {
		return UUID.randomUUID().toString().replace("-", "").substring(0, length);
	}

	private record TestOperator(UUID id, String loginId) {
	}

}
