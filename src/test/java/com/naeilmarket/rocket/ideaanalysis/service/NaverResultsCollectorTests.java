package com.naeilmarket.rocket.ideaanalysis.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.naeilmarket.rocket.naver.NaverDatalabClient;
import com.naeilmarket.rocket.naver.NaverProperties;
import com.naeilmarket.rocket.naver.NaverSearchAdClient;
import com.naeilmarket.rocket.support.FakeNaverServer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ROC-195: 네이버 키가 설정되지 않은 환경의 본문 만들기. 데이터랩 키가 없으면 부르지 않고 모든 항목을 {@code failed}(AUTH)로, 검색광고 키가 없으면
 * {@code searchVolume}을 빈 목록으로 보낸다. 흐름은 멈추지 않는다(공통 ADR-014·025).
 */
class NaverResultsCollectorTests {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-04T03:00:00Z"), ZoneOffset.UTC);

	private FakeNaverServer naver;

	@BeforeEach
	void startServer() {
		this.naver = FakeNaverServer.start();
	}

	@AfterEach
	void stopServer() {
		this.naver.stop();
	}

	@Test
	@DisplayName("ROC-195: 키가 하나도 없으면 네이버를 부르지 않고 요소·합성어 항목은 failed(AUTH), 검색 수는 빈 목록이다")
	void withoutKeys() {
		NaverProperties properties = new NaverProperties(
				new NaverProperties.Datalab(this.naver.baseUrl(), "", "", "50000006"),
				new NaverProperties.SearchAd(this.naver.baseUrl(), "", "", ""), Duration.ofSeconds(3),
				Duration.ofSeconds(5), 8);
		NaverResultsCollector collector = new NaverResultsCollector(new NaverDatalabClient(properties),
				new NaverSearchAdClient(properties, CLOCK), properties, CLOCK);

		JsonNode body = JSON.valueToTree(collector.collect(JSON.readTree("""
				{"category":{"id":1,"path":["식품","라면","봉지라면"],"naverCategoryCode":"50001234"},
				 "elements":[{"term":"트러플","type":"ingredient","compoundCandidates":[{"product":"봉지라면","terms":["트러플봉지라면"]}]},
				  {"term":"봉지라면","type":"product","compoundCandidates":[]}],
				 "combinations":[]}
				"""), "req_0123456789ab"));

		assertThat(body.get("period").toString())
			.isEqualTo("{\"startDate\":\"2026-09-07\",\"endDate\":\"2026-11-01\",\"timeUnit\":\"week\"}");
		assertThat(body.get("groups")).hasSize(2);
		assertThat(body.get("groups").get(0).get("items")).allSatisfy((item) -> {
			assertThat(item.get("status").stringValue()).isEqualTo("failed");
			assertThat(item.get("errorCode").stringValue()).isEqualTo("AUTH");
		});
		assertThat(body.get("groups").get(1).get("items").get(0).get("errorCode").stringValue()).isEqualTo("AUTH");
		assertThat(body.get("searchVolume").isEmpty()).isTrue();
		assertThat(this.naver.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-195: 1차 결과에 쓸 요소가 없으면(계약과 다름) 본문을 만들지 않는다")
	void noUsableElements() {
		NaverProperties properties = new NaverProperties(
				new NaverProperties.Datalab(this.naver.baseUrl(), "", "", "50000006"),
				new NaverProperties.SearchAd(this.naver.baseUrl(), "", "", ""), Duration.ofSeconds(3),
				Duration.ofSeconds(5), 8);
		NaverResultsCollector collector = new NaverResultsCollector(new NaverDatalabClient(properties),
				new NaverSearchAdClient(properties, CLOCK), properties, CLOCK);

		assertThatThrownBy(() -> collector.collect(JSON.readTree("{\"elements\":[{\"type\":\"product\"}]}"), "req_1"))
			.isInstanceOf(IllegalArgumentException.class);
		assertThat(this.naver.requests()).isEmpty();
	}

}
