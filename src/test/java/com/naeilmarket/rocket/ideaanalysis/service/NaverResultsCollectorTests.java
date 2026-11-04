package com.naeilmarket.rocket.ideaanalysis.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.naeilmarket.rocket.naver.GroupPoint;
import com.naeilmarket.rocket.naver.NaverDatalabClient;
import com.naeilmarket.rocket.naver.NaverPeriod;
import com.naeilmarket.rocket.naver.NaverProperties;
import com.naeilmarket.rocket.naver.NaverResult;
import com.naeilmarket.rocket.naver.NaverSearchAdClient;
import com.naeilmarket.rocket.naver.TrendPoint;
import com.naeilmarket.rocket.support.FakeNaverServer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ROC-195: 1차 결과로 {@code naver-results} 본문을 만드는 규칙. 키가 없을 때, 단계별 실패 격리, 최소 본문, 검색광고 힌트 정리·매칭, 합성어 후보
 * 선택, AI 입력 상한(20자) 거르기를 가짜 네이버 서버로 확인한다.
 */
class NaverResultsCollectorTests {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-04T03:00:00Z"), ZoneOffset.UTC);

	private static final String KEYWORDS = "/v1/datalab/shopping/category/keywords";

	private static final String KEYWORDS_TOOL = "/keywordstool";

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
		NaverProperties properties = properties(false);
		NaverResultsCollector collector = collector(properties, new NaverDatalabClient(properties));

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
	@DisplayName("ROC-195: 1차 결과에 쓸 요소가 없으면(계약과 다름) 본문도 최소 본문도 만들지 않는다")
	void noUsableElements() {
		NaverProperties properties = properties(false);
		NaverResultsCollector collector = collector(properties, new NaverDatalabClient(properties));
		JsonNode phaseOne = JSON.readTree("{\"elements\":[{\"type\":\"product\"}]}");

		assertThatThrownBy(() -> collector.collect(phaseOne, "req_1")).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> collector.minimal(phaseOne)).isInstanceOf(IllegalArgumentException.class);
		assertThat(this.naver.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-195: 최소 본문은 같은 기간, 요소 항목 모두 failed(HTTP_ERROR)·빈 값, compound 그룹 없음, searchVolume 빈 목록이고 네이버를 부르지 않는다")
	void minimalBody() {
		NaverProperties properties = properties(true);
		NaverResultsCollector collector = collector(properties, new NaverDatalabClient(properties));

		JsonNode body = JSON.valueToTree(collector.minimal(phaseOne()));

		assertThat(body).isEqualTo(JSON.readTree("""
				{"period":{"startDate":"2026-09-07","endDate":"2026-11-01","timeUnit":"week"},
				 "groups":[{"scope":"elements","categoryName":"식품","items":[
				  {"term":"트러플","queriedTerm":"트러플","type":"ingredient","status":"failed","errorCode":"HTTP_ERROR","weekly":[],"gender":[],"age":[]},
				  {"term":"짜장","queriedTerm":"짜장","type":"ingredient","status":"failed","errorCode":"HTTP_ERROR","weekly":[],"gender":[],"age":[]},
				  {"term":"Bagel","queriedTerm":"Bagel","type":"form","status":"failed","errorCode":"HTTP_ERROR","weekly":[],"gender":[],"age":[]},
				  {"term":"봉지라면","queriedTerm":"봉지라면","type":"product","status":"failed","errorCode":"HTTP_ERROR","weekly":[],"gender":[],"age":[]}]}],
				 "searchVolume":[]}
				"""));
		assertThat(this.naver.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-195: 단계에서 예상하지 못한 예외가 나면 그 단계의 항목만 failed(HTTP_ERROR)·빈 값이 되고 나머지는 그대로 만든다")
	void stagesAreIsolated() {
		NaverProperties properties = properties(true);
		stubSearchAd("[]");
		this.naver.respond("POST", KEYWORDS, 200, """
				{"results":[{"title":"트러플","data":[{"period":"2026-09-07","ratio":10}]},{"title":"짜장","data":[{"period":"2026-09-07","ratio":5}]},
				 {"title":"Bagel","data":[]},{"title":"봉지라면","data":[]}]}
				""");
		AtomicInteger compoundCalls = new AtomicInteger();
		NaverDatalabClient throwing = new NaverDatalabClient(properties) {

			@Override
			public NaverResult<Map<String, List<TrendPoint>>> keywordTrends(String categoryCode, List<String> keywords,
					NaverPeriod period, String requestId) {
				if (!"50000006".equals(categoryCode)) {
					compoundCalls.incrementAndGet();
					throw new IllegalStateException("compound broke");
				}
				return super.keywordTrends(categoryCode, keywords, period, requestId);
			}

			@Override
			public NaverResult<List<GroupPoint>> genderRatios(String categoryCode, String keyword, NaverPeriod period,
					String requestId) {
				throw new IllegalStateException("gender broke");
			}

		};
		this.naver.respond("POST", "/v1/datalab/shopping/category/keyword/age", 200,
				"{\"results\":[{\"title\":\"x\",\"data\":[{\"period\":\"2026-09-07\",\"group\":\"20\",\"ratio\":3}]}]}");

		JsonNode body = JSON.valueToTree(collector(properties, throwing).collect(phaseOne(), "req_1"));

		JsonNode truffle = body.get("groups").get(0).get("items").get(0);
		assertThat(truffle.get("status").stringValue()).isEqualTo("ok");
		assertThat(truffle.get("gender").isEmpty()).isTrue();
		assertThat(truffle.get("age")).hasSize(1);
		assertThat(compoundCalls).hasValue(1);
		assertThat(body.get("groups").get(1).get("items")).allSatisfy((item) -> {
			assertThat(item.get("status").stringValue()).isEqualTo("failed");
			assertThat(item.get("errorCode").stringValue()).isEqualTo("HTTP_ERROR");
		});
	}

	@Test
	@DisplayName("ROC-195: 검색 수는 공백을 빼고 대소문자를 무시해 맞추고, 한글·영문·숫자 밖의 문자가 남는 낱말({신상}·1+1)은 조회하지 않고 searchVolume에서도 뺀다")
	void searchVolumeMatchingAndHintFilter() {
		NaverProperties properties = properties(true);
		this.naver.respond("POST", KEYWORDS, 200, "{\"results\":[]}");
		stubSearchAd("""
				[{"relKeyword":"트러플","monthlyPcQcCnt":10,"monthlyMobileQcCnt":20},
				 {"relKeyword":"BAGEL","monthlyPcQcCnt":"< 10","monthlyMobileQcCnt":30},
				 {"relKeyword":"트러플 짜장","monthlyPcQcCnt":40,"monthlyMobileQcCnt":50}]
				""");
		JsonNode phaseOne = phaseOne();
		((tools.jackson.databind.node.ArrayNode) phaseOne.get("combinations")).add("{신상}").add("1+1");

		JsonNode body = JSON.valueToTree(collector(properties, new NaverDatalabClient(properties)).collect(phaseOne,
				"req_1"));

		assertThat(body.get("searchVolume").toString()).doesNotContain("{신상}", "1+1");
		assertThat(volume(body, "element", "트러플").toString()).contains("\"status\":\"ok\"", "\"monthlyPc\":10");
		assertThat(volume(body, "element", "Bagel").toString()).contains("\"status\":\"ok\"", "\"monthlyPc\":\"< 10\"");
		assertThat(volume(body, "combination", "트러플짜장").toString()).contains("\"monthlyMobile\":50");
		assertThat(volume(body, "element", "짜장").get("status").stringValue()).isEqualTo("no_data");
		assertThat(this.naver.requests("GET", KEYWORDS_TOOL)).extracting((request) -> request.queryParam("hintKeywords"))
			.allSatisfy((hints) -> assertThat(hints).doesNotContain("{", "+"));
	}

	@Test
	@DisplayName("ROC-195: 합성어는 상품 종류가 productTerm인 후보의 첫 낱말, 없으면 첫 후보의 첫 낱말을 조회한다. 20자를 넘는 요소·후보는 쓰지 않는다")
	void compoundCandidateChoiceAndLengthFilter() throws Exception {
		NaverProperties properties = properties(false);
		NaverResultsCollector collector = collector(properties, new NaverDatalabClient(properties));
		JsonNode phaseOne = JSON.readTree("""
				{"category":{"id":1,"path":["식품","라면","봉지라면"],"naverCategoryCode":"50001234"},
				 "elements":[
				  {"term":"짜장","type":"ingredient","compoundCandidates":[{"product":"컵라면","terms":["짜장컵라면"]},{"product":"봉지라면","terms":["짜장라면","짜장봉지라면"]}]},
				  {"term":"트러플","type":"ingredient","compoundCandidates":[{"product":"컵라면","terms":["트러플컵라면"]}]},
				  {"term":"냉동","type":"form","compoundCandidates":[{"product":"봉지라면","terms":["가나다라마바사아자차카타파하가나다라마바사"]}]},
				  {"term":"가나다라마바사아자차카타파하가나다라마바사","type":"ingredient","compoundCandidates":[]},
				  {"term":"봉지라면","type":"product","compoundCandidates":[]}],
				 "combinations":[]}
				""");

		JsonNode body = JSON.valueToTree(collector.collect(phaseOne, "req_1"));

		assertThat(body.get("groups").get(0).get("items")).extracting((item) -> item.get("term").stringValue())
			.containsExactly("짜장", "트러플", "냉동", "봉지라면");
		JsonNode compound = body.get("groups").get(1);
		assertThat(compound.get("productTerm").stringValue()).isEqualTo("봉지라면");
		assertThat(compound.get("items")).extracting((item) -> item.get("queriedTerm").stringValue())
			.containsExactly("짜장라면", "트러플컵라면");
	}

	@Test
	@DisplayName("ROC-195: 상품 종류 요소가 없으면 productTerm은 세부 카테고리 이름이다")
	void productTermFallsBackToLeafName() {
		NaverProperties properties = properties(false);
		JsonNode body = JSON.valueToTree(collector(properties, new NaverDatalabClient(properties)).collect(JSON.readTree("""
				{"category":{"id":1,"path":["식품","면","컵라면"],"naverCategoryCode":"50001235"},
				 "elements":[{"term":"짜장","type":"ingredient","compoundCandidates":[{"product":"컵라면","terms":["짜장컵라면"]}]}],
				 "combinations":[]}
				"""), "req_1"));

		assertThat(body.get("groups").get(1).get("productTerm").stringValue()).isEqualTo("컵라면");
		assertThat(body.get("groups").get(1).get("categoryName").stringValue()).isEqualTo("컵라면");
	}

	private JsonNode phaseOne() {
		return JSON.readTree("""
				{"category":{"id":1,"path":["식품","라면","봉지라면"],"naverCategoryCode":"50001234"},
				 "elements":[
				  {"term":"트러플","type":"ingredient","compoundCandidates":[{"product":"봉지라면","terms":["트러플봉지라면"]}]},
				  {"term":"짜장","type":"ingredient","compoundCandidates":[{"product":"봉지라면","terms":["짜장라면"]}]},
				  {"term":"Bagel","type":"form","compoundCandidates":[]},
				  {"term":"봉지라면","type":"product","compoundCandidates":[]}],
				 "combinations":["트러플짜장"]}
				""");
	}

	private void stubSearchAd(String keywordList) {
		this.naver.respond("GET", KEYWORDS_TOOL, 200, "{\"keywordList\":" + keywordList + "}");
	}

	private static JsonNode volume(JsonNode body, String kind, String term) {
		for (JsonNode volume : body.get("searchVolume")) {
			if (volume.get("kind").stringValue().equals(kind) && volume.get("term").stringValue().equals(term)) {
				return volume;
			}
		}
		throw new AssertionError("no searchVolume " + kind + " " + term);
	}

	private NaverResultsCollector collector(NaverProperties properties, NaverDatalabClient datalab) {
		return new NaverResultsCollector(datalab, new NaverSearchAdClient(properties, CLOCK), properties, CLOCK);
	}

	private NaverProperties properties(boolean keys) {
		return new NaverProperties(
				new NaverProperties.Datalab(this.naver.baseUrl(), keys ? "id" : "", keys ? "secret" : "", "50000006"),
				new NaverProperties.SearchAd(this.naver.baseUrl(), keys ? "1" : "", keys ? "key" : "",
						keys ? "secret" : ""),
				Duration.ofSeconds(3), Duration.ofSeconds(5), 8);
	}

}
