package com.naeilmarket.rocket.company.controller;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.ThreadLocalRandom;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.common.security.PasswordHasher;
import com.naeilmarket.rocket.company.persistence.CompanyRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.scrypt.SCryptPasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static com.naeilmarket.rocket.support.RefreshCookieAssertions.assertRefreshCookieIssued;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * POST /api/v1/companies를 PostgreSQL 17(Testcontainers)까지 실제로 거쳐 확인한다.
 * 테스트끼리 같은 DB를 쓰므로 아이디·사업자등록번호는 매번 새로 만든다.
 * 리포지토리 spy는 기본적으로 실제 동작을 그대로 하고, 동시 가입을 흉내 낼 때만 사전 중복 확인을 건너뛰게 한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class CompanySignupApiTests {

	private static final String PASSWORD = "s3cret-pass!";

	private static final String UUID_PATTERN = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$";

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private PasswordEncoder passwordEncoder;

	@Autowired
	private JwtTokenService tokens;

	@MockitoSpyBean
	private CompanyRepository companies;

	@MockitoSpyBean
	private PasswordHasher passwordHasher;

	@Test
	@DisplayName("가입하면 201과 accessToken·tokenType·company 객체(id·name·maskedBizRegNo)만 돌려준다")
	void signUpReturnsCreatedCompany() throws Exception {
		String bizRegNo = uniqueBizRegNo();

		signUp("가온식품", bizRegNo, uniqueLoginId(), PASSWORD, PASSWORD).andExpect(status().isCreated())
			.andExpect(jsonPath("$.company.id").value(matchesPattern(UUID_PATTERN)))
			.andExpect(jsonPath("$.company.name").value("가온식품"))
			.andExpect(jsonPath("$.company.maskedBizRegNo")
				.value(bizRegNo.substring(0, 3) + "-" + bizRegNo.substring(3, 5) + "-*****"))
			.andExpect(jsonPath("$.company.length()").value(3))
			.andExpect(jsonPath("$.accessToken").isString())
			.andExpect(jsonPath("$.tokenType").value("Bearer"))
			.andExpect(jsonPath("$.length()").value(3));
	}

	@Test
	@DisplayName("가입 직후 로그인 상태가 된다: 새 기업의 accessToken과 refreshToken 쿠키를 준다")
	void signUpIssuesTokens() throws Exception {
		MvcResult result = signUp("가온식품", uniqueBizRegNo(), uniqueLoginId(), PASSWORD, PASSWORD)
			.andExpect(status().isCreated())
			.andReturn();

		String body = result.getResponse().getContentAsString();
		String companyId = JsonPath.read(body, "$.company.id");
		String accessToken = JsonPath.read(body, "$.accessToken");
		assertThat(this.tokens.accessTokenDecoder().decode(accessToken).getSubject()).isEqualTo(companyId);
		String refreshToken = assertRefreshCookieIssued(result.getResponse());
		assertThat(this.tokens.verifyRefreshToken(refreshToken)).hasValueSatisfying((account) -> {
			assertThat(account.id()).hasToString(companyId);
			assertThat(account.role()).isEqualTo(AccountRole.COMPANY);
		});
		assertThat(body).doesNotContain(refreshToken);
	}

	@Test
	@DisplayName("하이픈을 넣은 사업자등록번호는 숫자 10자리로 저장하고, 상태는 active다")
	void storesBizRegNoDigitsOnly() throws Exception {
		String bizRegNo = uniqueBizRegNo();
		String loginId = uniqueLoginId();

		signUp("가온식품", hyphenated(bizRegNo), loginId, PASSWORD, PASSWORD).andExpect(status().isCreated());

		assertThat(this.jdbc.queryForMap("select \"bizRegNo\", status from company where \"loginId\" = ?", loginId))
			.containsEntry("bizRegNo", bizRegNo)
			.containsEntry("status", "active");
	}

	@Test
	@DisplayName("비밀번호는 원문이 아닌 scrypt 해시로 저장되고 원문으로 검증된다")
	void storesScryptPasswordHash() throws Exception {
		String loginId = uniqueLoginId();

		signUp("가온식품", uniqueBizRegNo(), loginId, PASSWORD, PASSWORD).andExpect(status().isCreated());

		String hash = this.jdbc.queryForObject("select \"passwordHash\" from company where \"loginId\" = ?",
				String.class, loginId);
		assertThat(hash).isNotEqualTo(PASSWORD).doesNotContain(PASSWORD);
		assertThat(this.passwordEncoder).isInstanceOf(SCryptPasswordEncoder.class);
		assertThat(SCryptPasswordEncoder.defaultsForSpringSecurity_v5_8().matches(PASSWORD, hash)).isTrue();
		assertThat(this.passwordEncoder.matches("wrong-password", hash)).isFalse();
	}

	@Test
	@DisplayName("비밀번호 해시는 DB 트랜잭션 밖에서 계산한다")
	void hashesPasswordOutsideTransaction() throws Exception {
		AtomicReference<Boolean> transactionActive = new AtomicReference<>();
		doAnswer((invocation) -> {
			transactionActive.set(TransactionSynchronizationManager.isActualTransactionActive());
			return invocation.callRealMethod();
		}).when(this.passwordHasher).encode(anyString());

		signUp("가온식품", uniqueBizRegNo(), uniqueLoginId(), PASSWORD, PASSWORD).andExpect(status().isCreated());

		assertThat(transactionActive.get()).isFalse();
	}

	@Test
	@DisplayName("회사명 앞뒤 공백은 빼고 저장한다")
	void stripsCompanyName() throws Exception {
		String loginId = uniqueLoginId();

		signUp("  가온식품 ", uniqueBizRegNo(), loginId, PASSWORD, PASSWORD).andExpect(status().isCreated())
			.andExpect(jsonPath("$.company.name").value("가온식품"));

		assertThat(this.jdbc.queryForObject("select name from company where \"loginId\" = ?", String.class, loginId))
			.isEqualTo("가온식품");
	}

	@Test
	@DisplayName("아이디는 4자와 20자(영문 소문자·숫자·밑줄)까지 허용한다")
	void acceptsLoginIdBoundaries() throws Exception {
		String suffix = randomHex(8);
		signUp("가온식품", uniqueBizRegNo(), "a_" + suffix.substring(0, 2), PASSWORD, PASSWORD)
			.andExpect(status().isCreated());
		signUp("가온식품", uniqueBizRegNo(), "b_" + randomHex(18), PASSWORD, PASSWORD)
			.andExpect(status().isCreated());
	}

	@Test
	@DisplayName("응답과 로그에 비밀번호·사업자등록번호 원문이 남지 않는다")
	void doesNotExposeSecrets(CapturedOutput output) throws Exception {
		String bizRegNo = uniqueBizRegNo();

		MvcResult result = signUp("가온식품", hyphenated(bizRegNo), uniqueLoginId(), PASSWORD, PASSWORD)
			.andExpect(status().isCreated())
			.andReturn();

		assertNoSecrets(result.getResponse().getContentAsString(), bizRegNo);
		assertNoSecrets(output.getAll(), bizRegNo);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "  " })
	@DisplayName("회사명이 없으면 COMPANY_NAME_REQUIRED")
	void rejectsMissingName(String name) throws Exception {
		expectError(name, uniqueBizRegNo(), uniqueLoginId(), PASSWORD, PASSWORD, 400, "COMPANY_NAME_REQUIRED");
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "12345", "123456789a", "12345678901", "123 45 67890", "１２３４５６７８９０", "1234567890",
			"123-45-67892" })
	@DisplayName("숫자 10자리가 아니거나 마지막 자리가 검증 숫자와 다른(ROC-108) 사업자등록번호는 INVALID_BIZ_REG_NO")
	void rejectsInvalidBizRegNo(String bizRegNo) throws Exception {
		expectError("가온식품", bizRegNo, uniqueLoginId(), PASSWORD, PASSWORD, 400, "INVALID_BIZ_REG_NO");
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "abc", "abcdefghijklmnopqrstu", "Gaon_food", "gaon-food", "gaon food", "가온식품" })
	@DisplayName("형식에 맞지 않는 아이디는 INVALID_LOGIN_ID")
	void rejectsInvalidLoginId(String loginId) throws Exception {
		expectError("가온식품", uniqueBizRegNo(), loginId, PASSWORD, PASSWORD, 400, "INVALID_LOGIN_ID");
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "1234567" })
	@DisplayName("8자 미만 비밀번호는 PASSWORD_TOO_SHORT")
	void rejectsShortPassword(String password) throws Exception {
		expectError("가온식품", uniqueBizRegNo(), uniqueLoginId(), password, password, 400, "PASSWORD_TOO_SHORT");
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "s3cret-pass?" })
	@DisplayName("비밀번호 확인이 다르면 PASSWORD_MISMATCH")
	void rejectsPasswordMismatch(String passwordConfirm) throws Exception {
		expectError("가온식품", uniqueBizRegNo(), uniqueLoginId(), PASSWORD, passwordConfirm, 400,
				"PASSWORD_MISMATCH");
	}

	@Test
	@DisplayName("이미 쓰는 아이디는 LOGIN_ID_TAKEN")
	void rejectsTakenLoginId() throws Exception {
		String loginId = uniqueLoginId();
		signUp("가온식품", uniqueBizRegNo(), loginId, PASSWORD, PASSWORD).andExpect(status().isCreated());

		expectError("다른식품", uniqueBizRegNo(), loginId, PASSWORD, PASSWORD, 409, "LOGIN_ID_TAKEN");
	}

	@Test
	@DisplayName("이미 가입된 사업자등록번호는 하이픈 유무와 관계없이 BIZ_REG_NO_TAKEN")
	void rejectsTakenBizRegNo() throws Exception {
		String bizRegNo = uniqueBizRegNo();
		signUp("가온식품", bizRegNo, uniqueLoginId(), PASSWORD, PASSWORD).andExpect(status().isCreated());

		expectError("다른식품", hyphenated(bizRegNo), uniqueLoginId(), PASSWORD, PASSWORD, 409, "BIZ_REG_NO_TAKEN");
	}

	@Test
	@DisplayName("사전 확인 뒤 동시에 같은 아이디가 저장되어도 DB 제약 위반을 LOGIN_ID_TAKEN으로 바꾼다")
	void translatesLoginIdUniqueViolation() throws Exception {
		String loginId = uniqueLoginId();
		signUp("가온식품", uniqueBizRegNo(), loginId, PASSWORD, PASSWORD).andExpect(status().isCreated());
		doReturn(false).when(this.companies).existsByLoginId(anyString());
		clearInvocations(this.companies);

		expectError("다른식품", uniqueBizRegNo(), loginId, PASSWORD, PASSWORD, 409, "LOGIN_ID_TAKEN");
		verify(this.companies).saveAndFlush(any());
	}

	@Test
	@DisplayName("사전 확인 뒤 동시에 같은 사업자등록번호가 저장되어도 BIZ_REG_NO_TAKEN이고 로그에 번호 원문이 없다")
	void translatesBizRegNoUniqueViolation(CapturedOutput output) throws Exception {
		String bizRegNo = uniqueBizRegNo();
		signUp("가온식품", bizRegNo, uniqueLoginId(), PASSWORD, PASSWORD).andExpect(status().isCreated());
		doReturn(false).when(this.companies).existsByBizRegNo(anyString());
		clearInvocations(this.companies);

		expectError("다른식품", bizRegNo, uniqueLoginId(), PASSWORD, PASSWORD, 409, "BIZ_REG_NO_TAKEN");
		verify(this.companies).saveAndFlush(any());
		assertNoSecrets(output.getAll(), bizRegNo);
	}

	private void expectError(String name, String bizRegNo, String loginId, String password, String passwordConfirm,
			int expectedStatus, String expectedCode) throws Exception {
		MvcResult result = signUp(name, bizRegNo, loginId, password, passwordConfirm)
			.andExpect(status().is(expectedStatus))
			.andExpect(jsonPath("$.error.code").value(expectedCode))
			.andExpect(jsonPath("$.error.requestId").isString())
			.andReturn();
		String body = result.getResponse().getContentAsString();
		if (password != null && !password.isEmpty()) {
			assertThat(body).doesNotContain(password);
		}
		String digits = (bizRegNo != null) ? bizRegNo.replace("-", "") : "";
		if (digits.length() == 10) {
			assertNoSecrets(body, digits);
		}
	}

	private ResultActions signUp(String name, String bizRegNo, String loginId, String password,
			String passwordConfirm) throws Exception {
		String body = """
				{"name":%s,"bizRegNo":%s,"loginId":%s,"password":%s,"passwordConfirm":%s}
				""".formatted(json(name), json(bizRegNo), json(loginId), json(password), json(passwordConfirm));
		return this.mvc.perform(post("/api/v1/companies").contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private static void assertNoSecrets(String text, String bizRegNo) {
		assertThat(text).doesNotContain(PASSWORD, bizRegNo, hyphenated(bizRegNo));
	}

	// 테스트 값에는 따옴표·역슬래시가 없다.
	private static String json(String value) {
		return (value != null) ? "\"" + value + "\"" : "null";
	}

	// 앞 9자리는 무작위, 마지막 자리는 검증 숫자로 맞춘다(ROC-108). 구현과 따로 계산해 테스트의 기준으로 쓴다.
	private static String uniqueBizRegNo() {
		String prefix = String.valueOf(ThreadLocalRandom.current().nextLong(100_000_000L, 1_000_000_000L));
		int[] weights = { 1, 3, 7, 1, 3, 7, 1, 3, 5 };
		int sum = 0;
		for (int i = 0; i < weights.length; i++) {
			sum += (prefix.charAt(i) - '0') * weights[i];
		}
		sum += (prefix.charAt(8) - '0') * 5 / 10;
		return prefix + (10 - sum % 10) % 10;
	}

	private static String hyphenated(String digits) {
		return digits.substring(0, 3) + "-" + digits.substring(3, 5) + "-" + digits.substring(5);
	}

	private static String uniqueLoginId() {
		return "co_" + randomHex(12);
	}

	private static String randomHex(int length) {
		StringBuilder hex = new StringBuilder();
		while (hex.length() < length) {
			hex.append(UUID.randomUUID().toString().replace("-", ""));
		}
		return hex.substring(0, length);
	}

}
