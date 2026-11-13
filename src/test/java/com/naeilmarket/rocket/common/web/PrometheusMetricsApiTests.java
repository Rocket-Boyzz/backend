package com.naeilmarket.rocket.common.web;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-105 백엔드 메트릭 노출(공통 ADR-046 결정 7). Prometheus가 읽는 {@code GET /actuator/prometheus}를 실제 필터 체인으로 확인한다.
 *
 * <p>
 * Boot 4는 테스트에서 메트릭 내보내기를 꺼 두므로 {@link AutoConfigureMetrics}를 붙여야 이 경로가 열린다. 요청 수·오류 수·응답 시간은
 * 테스트 전용 컨트롤러({@code /test/metrics/...})를 불러 만든 뒤, 다른 테스트가 만든 값과 섞이지 않게 이 경로의 {@code uri} 라벨만 본다.
 * </p>
 * <p>
 * prometheus는 기본으로 노출하지 않으므로(ROC-326) 배포 환경처럼 {@code ACTUATOR_EXPOSURE}로 켠 설정에서 확인한다. 기본 설정에서 막히는지는
 * {@link ActuatorExposureApiTests}가 본다.
 * </p>
 * TC 시나리오 없음: ROC-105 — 정상·실패 요청 뒤 요청 수·오류·응답 시간 메트릭을 /actuator/prometheus에서 확인한다.
 */
@SpringBootTest(properties = "ACTUATOR_EXPOSURE=health,info,prometheus")
@AutoConfigureMockMvc
@AutoConfigureMetrics
@Import({ TestcontainersConfiguration.class, PrometheusMetricsApiTests.MetricsProbeController.class })
class PrometheusMetricsApiTests {

	private static final String PROMETHEUS_PATH = "/actuator/prometheus";

	private static final String OK_URI = "/test/metrics/ok/{id}";

	private static final String MISSING_URI = "/test/metrics/missing/{id}";

	private static final String BOOM_URI = "/test/metrics/boom/{id}";

	private static final String COUNT = "http_server_requests_seconds_count";

	private static final Pattern UUID_PATTERN = Pattern
		.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JwtTokenService tokens;

	@Test
	@DisplayName("토큰 없이 GET하면 200과 Prometheus 텍스트 형식으로 응답한다")
	void servesPrometheusTextWithoutToken() throws Exception {
		this.mvc.perform(get(PROMETHEUS_PATH))
			.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
			.andExpect(content().string(containsString("# TYPE ")));
	}

	@Test
	@DisplayName("잘못된 Authorization 헤더가 있어도 공개 경로라 토큰을 읽지 않고 200이다")
	void ignoresInvalidTokenOnPublicPath() throws Exception {
		this.mvc.perform(get(PROMETHEUS_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer not-a-valid-token"))
			.andExpect(status().isOk());
	}

	@Test
	@DisplayName("정상 accessToken이 있어도 200이다")
	void acceptsValidTokenToo() throws Exception {
		String token = this.tokens.issueAccessToken(UUID.randomUUID(), AccountRole.COMPANY);

		this.mvc.perform(get(PROMETHEUS_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
			.andExpect(status().isOk());
	}

	@Test
	@DisplayName("공개는 GET뿐이라 토큰 없는 POST는 401이다")
	void rejectsPostWithoutToken() throws Exception {
		this.mvc.perform(post(PROMETHEUS_PATH)).andExpect(status().isUnauthorized());
	}

	@Test
	@DisplayName("/actuator/info는 공개 경로가 아니라 토큰 없이는 401이다")
	void keepsInfoProtected() throws Exception {
		this.mvc.perform(get("/actuator/info")).andExpect(status().isUnauthorized());
	}

	@Test
	@DisplayName("정상 요청은 status 200·outcome SUCCESS로 요청 수에 잡힌다")
	void countsSuccessfulRequest() throws Exception {
		double before = requestCount(OK_URI, "200", "SUCCESS");

		this.mvc.perform(probe("/test/metrics/ok/{id}", UUID.randomUUID())).andExpect(status().isOk());

		assertThat(requestCount(OK_URI, "200", "SUCCESS")).isEqualTo(before + 1);
	}

	@Test
	@DisplayName("업무 오류(4xx)는 status 404·outcome CLIENT_ERROR로 따로 잡힌다")
	void countsClientError() throws Exception {
		double before = requestCount(MISSING_URI, "404", "CLIENT_ERROR");
		double okBefore = requestCount(MISSING_URI, "200", "SUCCESS");

		this.mvc.perform(probe("/test/metrics/missing/{id}", UUID.randomUUID())).andExpect(status().isNotFound());

		assertThat(requestCount(MISSING_URI, "404", "CLIENT_ERROR")).isEqualTo(before + 1);
		assertThat(requestCount(MISSING_URI, "200", "SUCCESS")).isEqualTo(okBefore);
	}

	@Test
	@DisplayName("서버 오류(5xx)는 status 500·outcome SERVER_ERROR로 따로 잡힌다")
	void countsServerError() throws Exception {
		double before = requestCount(BOOM_URI, "500", "SERVER_ERROR");

		this.mvc.perform(probe("/test/metrics/boom/{id}", UUID.randomUUID())).andExpect(status().isInternalServerError());

		assertThat(requestCount(BOOM_URI, "500", "SERVER_ERROR")).isEqualTo(before + 1);
	}

	@Test
	@DisplayName("응답 시간은 합계(_sum)·최대(_max)와 3초 기준 버킷(le=\"3.0\")으로 노출된다")
	void exposesDurationSumMaxAndThreeSecondBucket() throws Exception {
		this.mvc.perform(probe("/test/metrics/ok/{id}", UUID.randomUUID())).andExpect(status().isOk());

		String scrape = scrape();

		assertThat(findLines(scrape, "http_server_requests_seconds_sum", OK_URI, "200")).hasSize(1);
		assertThat(findLines(scrape, "http_server_requests_seconds_max", OK_URI, "200")).hasSize(1);
		assertThat(findLines(scrape, "http_server_requests_seconds_bucket", OK_URI, "200"))
			.anyMatch((line) -> line.contains("le=\"3.0\""))
			.anyMatch((line) -> line.contains("le=\"+Inf\""));
	}

	@Test
	@DisplayName("경로 변수에 넣은 값은 라벨·응답 어디에도 없고 uri는 템플릿이다")
	void usesUriTemplateAndNoUniqueValues() throws Exception {
		UUID id = UUID.randomUUID();
		this.mvc.perform(probe("/test/metrics/ok/{id}", id)).andExpect(status().isOk());

		String scrape = scrape();

		assertThat(scrape).doesNotContain(id.toString());
		assertThat(findLines(scrape, COUNT, OK_URI, "200")).isNotEmpty();
		// 요청 지표 라벨 어디에도 UUID 모양 값(사용자 ID·상품 ID·jobId 등)이 없다.
		assertThat(Arrays.stream(scrape.split("\n")).filter((line) -> line.startsWith("http_server_requests")))
			.noneMatch((line) -> UUID_PATTERN.matcher(line).find());
	}

	/** 보호 경로(테스트 전용 컨트롤러)를 정상 토큰으로 부른다. 토큰이 없으면 Security가 401로 막는다(그 경우는 별도 테스트). */
	private MockHttpServletRequestBuilder probe(String template, UUID id) {
		String token = this.tokens.issueAccessToken(UUID.randomUUID(), AccountRole.COMPANY);
		return get(template, id).header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
	}

	@Test
	@DisplayName("Security가 401로 막은 요청의 경로 변수 값도 노출되지 않고 uri는 UNKNOWN이다")
	void hidesUniqueValuesOfRequestRejectedBySecurity() throws Exception {
		UUID id = UUID.randomUUID();
		double before = requestCount("UNKNOWN", "401", "CLIENT_ERROR");

		this.mvc.perform(get("/test/metrics/ok/{id}", id)).andExpect(status().isUnauthorized());

		String scrape = scrape();
		assertThat(scrape).doesNotContain(id.toString());
		assertThat(requestCount("UNKNOWN", "401", "CLIENT_ERROR")).isEqualTo(before + 1);
	}

	@Test
	@DisplayName("매핑 없는 경로(404)의 경로 값도 노출되지 않고 uri는 /**이다")
	void hidesUniqueValuesOfUnmappedPath() throws Exception {
		UUID id = UUID.randomUUID();
		double before = requestCount("/**", "404", "CLIENT_ERROR");

		this.mvc.perform(probe("/test/metrics/unmapped/{id}", id)).andExpect(status().isNotFound());

		String scrape = scrape();
		assertThat(scrape).doesNotContain(id.toString());
		assertThat(requestCount("/**", "404", "CLIENT_ERROR")).isEqualTo(before + 1);
	}

	private double requestCount(String uri, String status, String outcome) throws Exception {
		return findLines(scrape(), COUNT, uri, status).stream()
			.filter((line) -> line.contains("outcome=\"" + outcome + "\""))
			.mapToDouble((line) -> Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1)))
			.sum();
	}

	private static List<String> findLines(String scrape, String metric, String uri, String status) {
		return Arrays.stream(scrape.split("\n"))
			.filter((line) -> line.startsWith(metric + "{"))
			.filter((line) -> line.contains("uri=\"" + uri + "\""))
			.filter((line) -> line.contains("status=\"" + status + "\""))
			.toList();
	}

	private String scrape() throws Exception {
		return this.mvc.perform(get(PROMETHEUS_PATH))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
	}

	@RestController
	static class MetricsProbeController {

		@GetMapping("/test/metrics/ok/{id}")
		String ok(@PathVariable String id) {
			return "ok";
		}

		@GetMapping("/test/metrics/missing/{id}")
		String missing(@PathVariable String id) {
			throw new BusinessException(ErrorCode.NOT_FOUND);
		}

		@GetMapping("/test/metrics/boom/{id}")
		String boom(@PathVariable String id) {
			throw new IllegalStateException("의도한 서버 오류");
		}

	}

}
