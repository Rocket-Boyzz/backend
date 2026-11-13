package com.naeilmarket.rocket.naver;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import com.naeilmarket.rocket.support.FakeNaverServer;
import com.naeilmarket.rocket.support.FakeNaverServer.RecordedRequest;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ROC-195: 네이버 데이터랩 쇼핑인사이트·검색광고 클라이언트. 로컬 가짜 서버(실제 소켓)로 요청 모양(헤더·본문·서명), 응답 해석, 오류 → errorCode
 * 변환(시간 초과·401/403·429·5xx·형식 오류·연결 실패), 키가 없을 때 부르지 않음, 키 비노출을 확인한다.
 */
@ExtendWith(OutputCaptureExtension.class)
class NaverClientsTests {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String REQUEST_ID = "req_0123456789ab";

	private static final String DATALAB_ID = "datalab-id-value";

	private static final String DATALAB_SECRET = "datalab-secret-value";

	private static final String CUSTOMER = "1234567";

	private static final String API_KEY = "searchad-api-key-value";

	private static final String SECRET_KEY = "searchad-secret-key-value";

	private static final Instant NOW = Instant.parse("2026-11-04T03:00:00Z");

	private static final NaverPeriod PERIOD = new NaverPeriod(LocalDate.parse("2026-09-07"),
			LocalDate.parse("2026-11-01"));

	private FakeNaverServer naver;

	@BeforeEach
	void startServer() {
		this.naver = FakeNaverServer.start();
	}

	@AfterEach
	void stopServer() {
		this.naver.stop();
	}

	// ---- 데이터랩 ----

	@Test
	@DisplayName("ROC-195: 키워드 추이는 POST /shopping/v1/category/keywords에 키 헤더와 {기간, week, 분야, keyword[{name,param}]}를 보내고 title별 주별 값을 읽는다")
	void keywordTrendsRequestAndResponse() throws Exception {
		this.naver.respond("POST", NaverDatalabClient.KEYWORDS_PATH, 200, """
				{"startDate":"2026-09-07","endDate":"2026-11-01","timeUnit":"week","results":[
				 {"title":"트러플","keyword":["트러플"],"data":[{"period":"2026-09-07","ratio":73.19587},{"period":"2026-09-14","ratio":100}]},
				 {"title":"짜장","keyword":["짜장"],"data":[]}]}
				""");

		NaverResult<Map<String, List<TrendPoint>>> result = datalab(properties(Duration.ofSeconds(5), true, true))
			.keywordTrends("50000006", List.of("트러플", "짜장", "봉지라면"), PERIOD, REQUEST_ID);

		assertThat(result.isOk()).isTrue();
		assertThat(result.value()).containsOnlyKeys("트러플", "짜장");
		assertThat(result.value().get("트러플")).extracting(TrendPoint::period).containsExactly("2026-09-07", "2026-09-14");
		assertThat(result.value().get("트러플").get(0).ratio().doubleValue()).isEqualTo(73.19587);
		assertThat(result.value().get("짜장")).isEmpty();

		RecordedRequest sent = this.naver.requests().get(0);
		// ROC-226: 데이터랩 키는 네이버 API Hub(네이버 클라우드) 키라 API Hub 경로·헤더로 부른다. 옛 개발자센터 헤더는 보내지 않는다.
		assertThat(sent.path()).isEqualTo("/shopping/v1/category/keywords");
		assertThat(sent.header("X-NCP-APIGW-API-KEY-ID")).isEqualTo(DATALAB_ID);
		assertThat(sent.header("X-NCP-APIGW-API-KEY")).isEqualTo(DATALAB_SECRET);
		assertThat(sent.header("X-Naver-Client-Id")).isNull();
		assertThat(sent.header("X-Naver-Client-Secret")).isNull();
		assertThat(sent.header("Content-Type")).startsWith("application/json");
		assertThat(JSON.readTree(sent.body())).isEqualTo(JSON.readTree("""
				{"startDate":"2026-09-07","endDate":"2026-11-01","timeUnit":"week","category":"50000006",
				 "keyword":[{"name":"트러플","param":["트러플"]},{"name":"짜장","param":["짜장"]},{"name":"봉지라면","param":["봉지라면"]}]}
				"""));
	}

	@Test
	@DisplayName("ROC-195: 성별·연령은 키워드 하나를 보내고 {period, group, ratio}를 그대로 읽되 f·m, 10~60 밖의 구분 값은 뺀다")
	void genderAndAgeRatios() throws Exception {
		this.naver.respond("POST", NaverDatalabClient.GENDER_PATH, 200, """
				{"results":[{"title":"트러플","data":[{"period":"2026-09-07","group":"f","ratio":31.8},{"period":"2026-09-07","group":"m","ratio":92.2},{"period":"2026-09-07","group":"x","ratio":1}]}]}
				""");
		this.naver.respond("POST", NaverDatalabClient.AGE_PATH, 200, """
				{"results":[{"title":"트러플","data":[{"period":"2026-09-07","group":"10","ratio":1.3},{"period":"2026-09-07","group":"60","ratio":26}]}]}
				""");
		NaverDatalabClient client = datalab(properties(Duration.ofSeconds(5), true, true));

		NaverResult<List<GroupPoint>> gender = client.genderRatios("50000006", "트러플", PERIOD, REQUEST_ID);
		NaverResult<List<GroupPoint>> age = client.ageRatios("50000006", "트러플", PERIOD, REQUEST_ID);

		assertThat(gender.value()).extracting(GroupPoint::group).containsExactly("f", "m");
		assertThat(age.value()).extracting(GroupPoint::group).containsExactly("10", "60");
		assertThat(JSON.readTree(this.naver.requests("POST", NaverDatalabClient.GENDER_PATH).get(0).body()))
			.isEqualTo(JSON.readTree("""
					{"startDate":"2026-09-07","endDate":"2026-11-01","timeUnit":"week","category":"50000006","keyword":"트러플"}
					"""));
		// ROC-226: API Hub 경로
		assertThat(this.naver.requests()).extracting(RecordedRequest::path)
			.containsExactlyInAnyOrder("/shopping/v1/category/keyword/gender", "/shopping/v1/category/keyword/age");
	}

	@Test
	@DisplayName("ROC-226: 데이터랩 기본 주소는 네이버 API Hub(https://naverapihub.apigw.ntruss.com)다")
	void datalabDefaultBaseUrlIsApiHub() {
		NaverProperties.Datalab defaults = new Binder(new MapConfigurationPropertySource(Map.of()))
			.bindOrCreate("rocket.naver.datalab", NaverProperties.Datalab.class);

		assertThat(defaults.baseUrl()).isEqualTo("https://naverapihub.apigw.ntruss.com");
	}

	@ParameterizedTest(name = "{0} → {1}")
	@CsvSource({ "401, AUTH", "403, AUTH", "429, RATE_LIMITED", "500, HTTP_ERROR", "400, HTTP_ERROR" })
	@DisplayName("ROC-195: 데이터랩 오류 상태는 errorCode로 바꾼다(401·403 AUTH, 429 RATE_LIMITED, 그 밖 HTTP_ERROR)")
	void datalabErrorStatuses(int status, NaverErrorCode expected) {
		this.naver.respond("POST", NaverDatalabClient.KEYWORDS_PATH, status, "{\"errorMessage\":\"x\",\"errorCode\":\"024\"}");

		NaverResult<Map<String, List<TrendPoint>>> result = datalab(properties(Duration.ofSeconds(5), true, true))
			.keywordTrends("50000006", List.of("트러플"), PERIOD, REQUEST_ID);

		assertThat(result.isOk()).isFalse();
		assertThat(result.error()).isEqualTo(expected);
	}

	@Test
	@DisplayName("ROC-195: 형식이 틀린 응답(results 없음, ratio가 문자열)은 HTTP_ERROR다")
	void malformedDatalabResponse() {
		NaverDatalabClient client = datalab(properties(Duration.ofSeconds(5), true, true));
		this.naver.respond("POST", NaverDatalabClient.KEYWORDS_PATH, 200, "{\"items\":[]}");
		assertThat(client.keywordTrends("50000006", List.of("트러플"), PERIOD, REQUEST_ID).error())
			.isEqualTo(NaverErrorCode.HTTP_ERROR);

		this.naver.respond("POST", NaverDatalabClient.KEYWORDS_PATH, 200,
				"{\"results\":[{\"title\":\"트러플\",\"data\":[{\"period\":\"2026-09-07\",\"ratio\":\"73\"}]}]}");
		assertThat(client.keywordTrends("50000006", List.of("트러플"), PERIOD, REQUEST_ID).error())
			.isEqualTo(NaverErrorCode.HTTP_ERROR);
	}

	@Test
	@DisplayName("ROC-195: 응답 제한 시간을 넘으면 TIMEOUT, 연결할 수 없으면 HTTP_ERROR이고 다시 보내지 않는다")
	void timeoutAndConnectionFailure() {
		this.naver.respondAfter("POST", NaverDatalabClient.KEYWORDS_PATH, 200, "{\"results\":[]}", 1500);
		NaverResult<Map<String, List<TrendPoint>>> slow = datalab(properties(Duration.ofMillis(300), true, true))
			.keywordTrends("50000006", List.of("트러플"), PERIOD, REQUEST_ID);
		assertThat(slow.error()).isEqualTo(NaverErrorCode.TIMEOUT);
		assertThat(this.naver.requests()).hasSize(1);

		NaverDatalabClient client = datalab(properties(Duration.ofSeconds(5), true, true));
		this.naver.stop();
		assertThat(client.keywordTrends("50000006", List.of("트러플"), PERIOD, REQUEST_ID).error())
			.isEqualTo(NaverErrorCode.HTTP_ERROR);
	}

	@Test
	@DisplayName("ROC-195: 데이터랩 키가 없으면 부르지 않고 AUTH 실패다")
	void datalabWithoutKeysIsAuthWithoutCalling() {
		NaverDatalabClient client = datalab(properties(Duration.ofSeconds(5), false, true));

		assertThat(client.keywordTrends("50000006", List.of("트러플"), PERIOD, REQUEST_ID).error())
			.isEqualTo(NaverErrorCode.AUTH);
		assertThat(client.genderRatios("50000006", "트러플", PERIOD, REQUEST_ID).error()).isEqualTo(NaverErrorCode.AUTH);
		assertThat(this.naver.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-195: 키워드 그룹은 1~5개만 받는다(네이버 제한)")
	void keywordGroupLimit() {
		NaverDatalabClient client = datalab(properties(Duration.ofSeconds(5), true, true));

		assertThatThrownBy(() -> client.keywordTrends("50000006", List.of("a", "b", "c", "d", "e", "f"), PERIOD,
				REQUEST_ID))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> client.keywordTrends("50000006", List.of(), PERIOD, REQUEST_ID))
			.isInstanceOf(IllegalArgumentException.class);
	}

	// ---- 검색광고 ----

	@Test
	@DisplayName("ROC-195: 검색광고는 GET /keywordstool?hintKeywords=a,b&showDetail=1에 X-Timestamp·X-API-KEY·X-Customer·X-Signature(HMAC-SHA256)를 보내고 검색 수(정수·\"< 10\")를 읽는다")
	void searchAdRequestAndSignature() throws Exception {
		this.naver.respond("GET", NaverSearchAdClient.KEYWORDS_TOOL_PATH, 200, """
				{"keywordList":[{"relKeyword":"트러플","monthlyPcQcCnt":2190,"monthlyMobileQcCnt":25400},
				 {"relKeyword":"트러플라면","monthlyPcQcCnt":"< 10","monthlyMobileQcCnt":70},
				 {"relKeyword":"이상","monthlyPcQcCnt":"많음","monthlyMobileQcCnt":-1}]}
				""");
		NaverSearchAdClient client = new NaverSearchAdClient(properties(Duration.ofSeconds(5), true, true),
				Clock.fixed(NOW, ZoneOffset.UTC));

		NaverResult<List<KeywordVolume>> result = client.keywordVolumes(List.of("트러플", "트러플라면"), REQUEST_ID);

		assertThat(result.value()).containsExactly(new KeywordVolume("트러플", 2190L, 25400L),
				new KeywordVolume("트러플라면", "< 10", 70L), new KeywordVolume("이상", null, null));
		RecordedRequest sent = this.naver.requests().get(0);
		assertThat(sent.queryParam("hintKeywords")).isEqualTo("트러플,트러플라면");
		assertThat(sent.queryParam("showDetail")).isEqualTo("1");
		String timestamp = Long.toString(NOW.toEpochMilli());
		assertThat(sent.header("X-Timestamp")).isEqualTo(timestamp);
		assertThat(sent.header("X-API-KEY")).isEqualTo(API_KEY);
		assertThat(sent.header("X-Customer")).isEqualTo(CUSTOMER);
		assertThat(sent.header("X-Signature")).isEqualTo(hmac(SECRET_KEY, timestamp + ".GET./keywordstool"));
		assertThat(sent.headers().values()).doesNotContain(SECRET_KEY);
	}

	@Test
	@DisplayName("ROC-195: 힌트는 URI 변수로 엄격하게 인코딩한다({·}·+·% 그대로 퍼센트 인코딩, + → %2B). 공백·쉼표는 빼고 예외 없이 보낸다")
	void hintsAreStrictlyEncoded() {
		this.naver.respond("GET", NaverSearchAdClient.KEYWORDS_TOOL_PATH, 200, "{\"keywordList\":[]}");
		NaverSearchAdClient client = new NaverSearchAdClient(properties(Duration.ofSeconds(5), true, true),
				Clock.fixed(NOW, ZoneOffset.UTC));

		NaverResult<List<KeywordVolume>> result = client
			.keywordVolumes(List.of("{신상}", "1+1", "a,b", "50%", "트러플 라면"), REQUEST_ID);

		assertThat(result.isOk()).isTrue();
		RecordedRequest sent = this.naver.requests().get(0);
		String expected = String.join(",", List.of("{신상}", "1+1", "ab", "50%", "트러플라면")
			.stream()
			.map((hint) -> URLEncoder.encode(hint, StandardCharsets.UTF_8))
			.toList());
		assertThat(sent.rawQuery()).isEqualTo("hintKeywords=" + expected + "&showDetail=1");
		assertThat(sent.rawQuery()).contains("1%2B1", "%7B", "50%25");
		assertThat(sent.queryParam("hintKeywords")).isEqualTo("{신상},1+1,ab,50%,트러플라면");
	}

	@Test
	@DisplayName("ROC-195: 힌트 정리는 공백·쉼표만 빼고, 한글 음절·영문·숫자만 남는 낱말만 검색광고에 보낼 수 있다")
	void hintRules() {
		assertThat(NaverSearchAdClient.normalizeHint(" 트러플 짜장, 라면 ")).isEqualTo("트러플짜장라면");
		assertThat(NaverSearchAdClient.isSupportedHint("트러플Bagel123")).isTrue();
		assertThat(List.of("{신상}", "1+1", "50%", "a&b", "ㅋㅋ", "")).noneMatch(NaverSearchAdClient::isSupportedHint);
	}

	@Test
	@DisplayName("ROC-195: 검색광고 키가 하나라도 없으면 설정되지 않은 것으로 보고 부르지 않는다")
	void searchAdWithoutKeys() {
		NaverSearchAdClient client = new NaverSearchAdClient(properties(Duration.ofSeconds(5), true, false),
				Clock.fixed(NOW, ZoneOffset.UTC));

		assertThat(client.isConfigured()).isFalse();
		assertThat(client.keywordVolumes(List.of("트러플"), REQUEST_ID).error()).isEqualTo(NaverErrorCode.AUTH);
		assertThat(this.naver.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-195: 검색광고 401은 AUTH, 429는 RATE_LIMITED다")
	void searchAdErrors() {
		NaverSearchAdClient client = new NaverSearchAdClient(properties(Duration.ofSeconds(5), true, true),
				Clock.fixed(NOW, ZoneOffset.UTC));
		this.naver.respond("GET", NaverSearchAdClient.KEYWORDS_TOOL_PATH, 401, "{\"title\":\"x\"}");
		assertThat(client.keywordVolumes(List.of("트러플"), REQUEST_ID).error()).isEqualTo(NaverErrorCode.AUTH);
		this.naver.respond("GET", NaverSearchAdClient.KEYWORDS_TOOL_PATH, 429, "{\"title\":\"x\"}");
		assertThat(client.keywordVolumes(List.of("트러플"), REQUEST_ID).error()).isEqualTo(NaverErrorCode.RATE_LIMITED);
	}

	@Test
	@DisplayName("ROC-195: 키 값은 설정 객체 문자열·실패 로그에 남지 않고, 검색어도 로그에 남지 않는다")
	void secretsAndKeywordsNeverLogged(CapturedOutput output) {
		NaverProperties properties = properties(Duration.ofSeconds(5), true, true);
		this.naver.respond("POST", NaverDatalabClient.KEYWORDS_PATH, 500, "{}");
		this.naver.respond("GET", NaverSearchAdClient.KEYWORDS_TOOL_PATH, 500, "{}");

		datalab(properties).keywordTrends("50000006", List.of("비밀검색어"), PERIOD, REQUEST_ID);
		new NaverSearchAdClient(properties, Clock.fixed(NOW, ZoneOffset.UTC)).keywordVolumes(List.of("비밀검색어"),
				REQUEST_ID);

		assertThat(properties.toString()).doesNotContain(DATALAB_ID, DATALAB_SECRET, CUSTOMER, API_KEY, SECRET_KEY);
		assertThat(output.getAll()).contains("errorCode=HTTP_ERROR")
			.doesNotContain(DATALAB_ID, DATALAB_SECRET, API_KEY, SECRET_KEY, "비밀검색어");
	}

	@Test
	@DisplayName("ROC-195: 주소가 http(s) 절대 주소가 아니거나 userinfo가 있으면 기동하지 않고, 키에 공백이 있으면 값 없이 오류를 낸다")
	void invalidSettingsFailFast() {
		assertThatThrownBy(() -> new NaverProperties.Datalab("ftp://x", "", "", "50000006"))
			.isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> new NaverProperties.SearchAd("https://user:pw@api.searchad.naver.com", "", "", ""))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageNotContaining("pw");
		assertThatThrownBy(() -> new NaverProperties.SearchAd("https://api.searchad.naver.com", "1", "bad key", ""))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageNotContaining("bad key");
	}

	private NaverDatalabClient datalab(NaverProperties properties) {
		return new NaverDatalabClient(properties);
	}

	private NaverProperties properties(Duration readTimeout, boolean datalabKeys, boolean searchAdKeys) {
		return new NaverProperties(
				new NaverProperties.Datalab(this.naver.baseUrl(), datalabKeys ? DATALAB_ID : "",
						datalabKeys ? DATALAB_SECRET : "", "50000006"),
				new NaverProperties.SearchAd(this.naver.baseUrl(), searchAdKeys ? CUSTOMER : "",
						searchAdKeys ? API_KEY : "", SECRET_KEY),
				Duration.ofSeconds(3), readTimeout, 8);
	}

	private static String hmac(String key, String message) throws Exception {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		return Base64.getEncoder().encodeToString(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
	}

	@SuppressWarnings("unused")
	private static JsonNode tree(String json) {
		return JSON.readTree(json);
	}

}
