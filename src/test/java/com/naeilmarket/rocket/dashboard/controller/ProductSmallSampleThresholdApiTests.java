package com.naeilmarket.rocket.dashboard.controller;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.dashboard.MetricsTestData;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;
import com.naeilmarket.rocket.support.MutableClock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * ROC-137 소표본 기준값은 설정 {@code rocket.dashboard.small-sample-viewers}로 바꿀 수 있다(초안 5.1절, ADR-016 "제안 상태 — 설정값으로
 * 둘 것"). 기준을 10명으로 바꾸면 core와 추이 칸 모두 10명 미만만 소표본이고, 기본값 30명은 쓰지 않는다.
 *
 * <p>
 * 설정이 달라 따로 테스트 컨텍스트(PostgreSQL 컨테이너 포함)를 만든다.
 */
@SpringBootTest(properties = "rocket.dashboard.small-sample-viewers=" + ProductSmallSampleThresholdApiTests.THRESHOLD)
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProductSmallSampleThresholdApiTests {

	static final int THRESHOLD = 10;

	private static final LocalDate OCT_26 = LocalDate.of(2026, 10, 26);

	private static final Instant LISTED_AT = MetricsTestData.kst(OCT_26, LocalTime.of(10, 0));

	private static final Instant NOW = MetricsTestData.kst(LocalDate.of(2026, 11, 8), LocalTime.NOON);

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private MutableClock clock;

	private MetricsTestData data;

	@BeforeEach
	void fixClock() {
		this.clock.fixAt(NOW);
		this.data = new MetricsTestData(this.jdbc);
	}

	@AfterEach
	void resetClock() {
		this.clock.reset();
	}

	@ParameterizedTest(name = "[{index}] 기준 10명, 고유 조회자 {0}명 → smallSample {1}")
	@CsvSource({ "9, true", "10, false", "11, false", "29, false" })
	@DisplayName("ROC-137: 기준을 10명으로 바꾸면 core와 추이 칸 모두 10명 미만만 소표본이다(29명도 소표본이 아니다)")
	void thresholdComesFromSetting(int viewers, boolean expected) throws Exception {
		UUID companyId = this.data.insertCompany();
		TestProduct product = this.data.insertListedProduct(companyId, LISTED_AT);
		for (int i = 0; i < viewers; i++) {
			this.data.view(product, this.data.insertConsumer(), MetricsTestData.kst(OCT_26.plusDays(1), LocalTime.NOON));
		}

		MvcResult result = this.mvc
			.perform(get("/api/v1/company/products/" + product.id() + "/metrics").param("unit", "week")
				.header(HttpHeaders.AUTHORIZATION,
						"Bearer " + this.tokens.issueAccessToken(companyId, AccountRole.COMPANY)))
			.andReturn();
		String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);

		assertThat(result.getResponse().getStatus()).as(body).isEqualTo(200);
		assertThat((Integer) JsonPath.read(body, "$.core.uniqueViewers")).isEqualTo(viewers);
		assertThat((Boolean) JsonPath.read(body, "$.core.smallSample")).isEqualTo(expected);
		assertThat((Boolean) JsonPath.read(body, "$.trend[0].smallSample")).isEqualTo(expected);
		// 조회자가 없는 2주차 칸은 기준과 관계없이 소표본이다
		assertThat((Boolean) JsonPath.read(body, "$.trend[1].smallSample")).isTrue();
	}

}
