package com.naeilmarket.rocket.dashboard.controller;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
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
 * ROC-317 가격 평가 분포의 소표본 기준값은 설정 {@code rocket.dashboard.small-sample-price-ratings}로 바꿀 수 있다. 기준을 10건으로 바꾸면
 * {@code priceSurvey.smallSample}만 10건 미만 기준으로 바뀌고, 고유 조회자 기준({@code core.smallSample}, 기본 30명)은 그대로다.
 *
 * <p>
 * 설정이 달라 따로 테스트 컨텍스트(PostgreSQL 컨테이너 포함)를 만든다.
 */
@SpringBootTest(properties = "rocket.dashboard.small-sample-price-ratings=" + ProductPriceSurveyThresholdApiTests.THRESHOLD)
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProductPriceSurveyThresholdApiTests {

	static final int THRESHOLD = 10;

	private static final Instant LISTED_AT = Instant.parse("2026-10-26T01:00:00Z");

	private static final Instant NOW = Instant.parse("2026-11-08T03:00:00Z");

	private static final Instant IN_PERIOD = Instant.parse("2026-10-28T03:00:00Z");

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

	@ParameterizedTest(name = "[{index}] 기준 10건, 응답 {0}건 → priceSurvey.smallSample {1}")
	@CsvSource({ "9, true", "10, false", "11, false", "29, false" })
	@DisplayName("ROC-317: 기준을 10건으로 바꾸면 10건 미만만 소표본이다(29건도 소표본이 아니다). 고유 조회자 기준(core.smallSample)은 30명 그대로다")
	void thresholdComesFromSetting(int responses, boolean expected) throws Exception {
		UUID companyId = this.data.insertCompany();
		TestProduct product = this.data.insertListedProduct(companyId, LISTED_AT);
		this.data.rateNewOrders(product, "fair", responses, IN_PERIOD, IN_PERIOD.plusSeconds(60));
		// 조회자는 10명뿐이라 고유 조회자 기준(30명)으로는 소표본이다
		for (int i = 0; i < 10; i++) {
			this.data.view(product, this.data.insertConsumer(), IN_PERIOD);
		}

		MvcResult result = this.mvc
			.perform(get("/api/v1/company/products/" + product.id() + "/metrics").header(HttpHeaders.AUTHORIZATION,
					"Bearer " + this.tokens.issueAccessToken(companyId, AccountRole.COMPANY)))
			.andReturn();
		String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);

		assertThat(result.getResponse().getStatus()).as(body).isEqualTo(200);
		assertThat((Integer) JsonPath.read(body, "$.proposed.priceSurvey.responses")).isEqualTo(responses);
		assertThat((Boolean) JsonPath.read(body, "$.proposed.priceSurvey.smallSample")).isEqualTo(expected);
		assertThat((Integer) JsonPath.read(body, "$.core.uniqueViewers")).isEqualTo(10);
		assertThat((Boolean) JsonPath.read(body, "$.core.smallSample")).isTrue();
	}

}
