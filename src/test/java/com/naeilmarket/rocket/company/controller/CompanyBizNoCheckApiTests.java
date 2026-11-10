package com.naeilmarket.rocket.company.controller;

import java.util.UUID;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.support.BizRegNos;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * POST /api/v1/companies/bizno-check(기업 가입 1단계, API 명세서 §4 #4, ROC-108)를 PostgreSQL 17(Testcontainers)까지
 * 실제로 거쳐 확인한다. 테스트끼리 같은 DB를 쓰므로 사업자등록번호는 매번 새로 만든다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class CompanyBizNoCheckApiTests {

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	@DisplayName("ROC-108: 가입되지 않은 맞는 번호면 토큰 없이 200 { available: true, maskedBizRegNo }이고 계정은 만들지 않는다")
	void availableNumber() throws Exception {
		String bizRegNo = BizRegNos.unique();
		int before = companyCount();

		MvcResult result = check("가온식품", BizRegNos.hyphenated(bizRegNo)).andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(true))
			.andExpect(jsonPath("$.maskedBizRegNo")
				.value(bizRegNo.substring(0, 3) + "-" + bizRegNo.substring(3, 5) + "-*****"))
			.andReturn();

		assertThat(result.getResponse().getContentAsString()).doesNotContain(bizRegNo,
				BizRegNos.hyphenated(bizRegNo));
		assertThat(companyCount()).isEqualTo(before);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "   " })
	@DisplayName("ROC-108: 회사명이 없으면 사업자등록번호보다 먼저 COMPANY_NAME_REQUIRED")
	void nameRequired(String name) throws Exception {
		expectError(name, "12345", 400, "COMPANY_NAME_REQUIRED");
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "12345", "123456789a", "12345678901", "１２３４５６７８９１" })
	@DisplayName("ROC-108: 숫자 10자리가 아니면 INVALID_BIZ_REG_NO")
	void invalidNumber(String bizRegNo) throws Exception {
		expectError("가온식품", bizRegNo, 400, "INVALID_BIZ_REG_NO");
	}

	@Test
	@DisplayName("ROC-246: 마지막 자리가 검증 숫자와 달라도 가입되지 않은 숫자 10자리면 200 available")
	void acceptsWrongCheckDigit() throws Exception {
		check("가온식품", BizRegNos.uniqueWithWrongCheckDigit()).andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(true));
	}

	@Test
	@DisplayName("ROC-108: 이미 가입된 번호는 하이픈 유무와 관계없이 409 BIZ_REG_NO_TAKEN이고 응답·로그에 번호 원문이 없다")
	void takenNumber(CapturedOutput output) throws Exception {
		String bizRegNo = BizRegNos.unique();
		this.jdbc.update("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash") values ('기존식품', ?, ?, 'not-a-real-hash')
				""", bizRegNo, "co_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));

		expectError("가온식품", bizRegNo, 409, "BIZ_REG_NO_TAKEN");
		expectError("가온식품", BizRegNos.hyphenated(bizRegNo), 409, "BIZ_REG_NO_TAKEN");
		assertThat(output.getAll()).doesNotContain(bizRegNo, BizRegNos.hyphenated(bizRegNo));
	}

	private void expectError(String name, String bizRegNo, int expectedStatus, String expectedCode) throws Exception {
		MvcResult result = check(name, bizRegNo).andExpect(status().is(expectedStatus))
			.andExpect(jsonPath("$.error.code").value(expectedCode))
			.andExpect(jsonPath("$.error.requestId").isString())
			.andReturn();
		String digits = (bizRegNo != null) ? bizRegNo.replace("-", "") : "";
		if (digits.length() == 10) {
			assertThat(result.getResponse().getContentAsString()).doesNotContain(digits);
		}
	}

	private ResultActions check(String name, String bizRegNo) throws Exception {
		String body = "{\"name\":%s,\"bizRegNo\":%s}".formatted(json(name), json(bizRegNo));
		return this.mvc.perform(
				post("/api/v1/companies/bizno-check").contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private int companyCount() {
		return this.jdbc.queryForObject("select count(*) from company", Integer.class);
	}

	// 테스트 값에는 따옴표·역슬래시가 없다.
	private static String json(String value) {
		return (value != null) ? "\"" + value + "\"" : "null";
	}

}
