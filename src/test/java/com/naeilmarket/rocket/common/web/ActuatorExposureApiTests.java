package com.naeilmarket.rocket.common.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import com.naeilmarket.rocket.TestcontainersConfiguration;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-326 Actuator 기본 노출 범위. {@code ACTUATOR_EXPOSURE} 없이 뜬 backend에 토큰 없이 닿았을 때 메트릭·설정이 보이지 않는지 확인한다.
 *
 * <p>
 * {@link AutoConfigureMetrics}로 Prometheus 메트릭 내보내기를 켜 둔다. 그래야 엔드포인트가 만들어질 수 있는 상태에서도 노출 설정이 막는지 볼 수
 * 있다(끄면 설정과 관계없이 경로가 없어 테스트가 의미 없이 통과한다).
 * </p>
 * TC 시나리오 없음: ROC-326 — ARTEX 점검에서 토큰 없는 GET /actuator/prometheus가 200이던 문제의 회귀 방지.
 */
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureMetrics
@Import(TestcontainersConfiguration.class)
class ActuatorExposureApiTests {

	@Autowired
	private MockMvc mvc;

	@Test
	@DisplayName("기본 설정에서 토큰 없는 GET /actuator/prometheus는 메트릭 없이 404다")
	void hidesPrometheusByDefault() throws Exception {
		this.mvc.perform(get("/actuator/prometheus"))
			.andExpect(status().isNotFound())
			.andExpect(content().string(not(containsString("# TYPE "))));
	}

	@ParameterizedTest
	@ValueSource(strings = { "/actuator/env", "/actuator/configprops", "/actuator/heapdump", "/actuator/metrics",
			"/actuator/beans", "/actuator/loggers" })
	@DisplayName("민감 엔드포인트는 토큰 없이 401이다")
	void keepsSensitiveEndpointsClosed(String path) throws Exception {
		this.mvc.perform(get(path)).andExpect(status().isUnauthorized());
	}

	@Test
	@DisplayName("토큰 없는 GET /actuator/health는 200이고 상태만 보여 준다")
	void healthShowsStatusOnly() throws Exception {
		this.mvc.perform(get("/actuator/health"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("UP"))
			.andExpect(jsonPath("$.components").doesNotExist())
			.andExpect(jsonPath("$.details").doesNotExist());
	}

}
