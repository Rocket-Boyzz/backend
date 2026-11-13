package com.naeilmarket.rocket.naver;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;

/**
 * 네이버 데이터랩 쇼핑인사이트 클라이언트(ROC-195, docs/adr/2026-11-04-idea-analysis.md). 키워드별 주별 클릭 지수와 키워드 하나의 성별·연령별 지수를
 * 조회한다.
 *
 * <ul>
 * <li>{@code POST /shopping/v1/category/keywords}: 한 분야에서 키워드 그룹 최대 5개({@link #MAX_KEYWORD_GROUPS}). 지수는 이 요청
 * 안에서만 비교할 수 있다(가장 큰 값이 100).</li>
 * <li>{@code POST /shopping/v1/category/keyword/gender}·{@code /age}: 한 분야·키워드 하나.</li>
 * <li>네이버 API Hub(네이버 클라우드) 방식으로 부른다(ROC-226): 주소 {@code https://naverapihub.apigw.ntruss.com}, 헤더 {@code X-NCP-APIGW-API-KEY-ID}·{@code X-NCP-APIGW-API-KEY}. 데이터랩 키가 API Hub에서 발급한 키라, 옛 개발자센터 방식({@code openapi.naver.com}, {@code X-Naver-Client-*})으로 부르면 401(errorCode 024)이다. 키가 설정되지 않았으면 부르지 않고 {@code AUTH}로 실패한다.</li>
 * <li>재시도하지 않는다. 검색어·키는 로그에 남기지 않는다.</li>
 * </ul>
 */
@Component
@EnableConfigurationProperties(NaverProperties.class)
public class NaverDatalabClient {

	private static final Logger logger = LoggerFactory.getLogger(NaverDatalabClient.class);

	/** 쇼핑인사이트 키워드 비교 한 요청의 최대 키워드 그룹 수(네이버 API 제한). */
	public static final int MAX_KEYWORD_GROUPS = 5;

	static final String KEYWORDS_PATH = "/shopping/v1/category/keywords";

	static final String GENDER_PATH = "/shopping/v1/category/keyword/gender";

	static final String AGE_PATH = "/shopping/v1/category/keyword/age";

	private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

	private static final Set<String> GENDER_GROUPS = Set.of("f", "m");

	/** 네이버 연령 6구간(60은 60대 이상). AI 트렌드 입력도 같은 6구간이다(ai#72 {@code AgePoint}). */
	private static final Set<String> AGE_GROUPS = Set.of("10", "20", "30", "40", "50", "60");

	private final NaverProperties.Datalab settings;

	private final NaverHttp http;

	public NaverDatalabClient(NaverProperties properties) {
		this.settings = properties.datalab();
		this.http = new NaverHttp(properties);
	}

	/**
	 * 키워드 그룹별 주별 클릭 지수. 그룹 이름과 검색어는 같은 낱말 하나다({@code {name: k, param: [k]}}).
	 * @param categoryCode 쇼핑 분야 코드
	 * @param keywords 1~5개, 서로 다른 값
	 * @return 키워드 → 주별 지수(요청 순서). 네이버가 결과를 주지 않은 키워드는 없다(값 없음으로 본다). 값이 없는 주는 네이버가 빼고 주므로 채우지 않는다
	 */
	public NaverResult<Map<String, List<TrendPoint>>> keywordTrends(String categoryCode, List<String> keywords,
			NaverPeriod period, String requestId) {
		if (keywords.isEmpty() || keywords.size() > MAX_KEYWORD_GROUPS) {
			throw new IllegalArgumentException("keywords must have 1 to " + MAX_KEYWORD_GROUPS + " items");
		}
		List<KeywordGroup> groups = keywords.stream().map((keyword) -> new KeywordGroup(keyword, List.of(keyword))).toList();
		NaverResult<JsonNode> response = post("keywords", KEYWORDS_PATH,
				new KeywordsRequest(period.startDate().toString(), period.endDate().toString(), NaverPeriod.TIME_UNIT,
						categoryCode, groups),
				requestId);
		if (!response.isOk()) {
			return NaverResult.failed(response.error());
		}
		JsonNode results = response.value().get("results");
		if (results == null || !results.isArray()) {
			return NaverHttp.malformed("keywords", requestId, "results is not an array");
		}
		Map<String, List<TrendPoint>> trends = new LinkedHashMap<>();
		for (JsonNode result : results) {
			JsonNode title = result.get("title");
			List<TrendPoint> points = trendPoints(result.get("data"));
			if (title == null || !title.isString() || points == null) {
				return NaverHttp.malformed("keywords", requestId, "result has no usable title/data");
			}
			if (keywords.contains(title.stringValue())) {
				trends.put(title.stringValue(), points);
			}
		}
		return NaverResult.ok(trends);
	}

	/** 키워드 하나의 성별 주별 지수({@code group} f·m). 다른 구분 값은 뺀다. */
	public NaverResult<List<GroupPoint>> genderRatios(String categoryCode, String keyword, NaverPeriod period,
			String requestId) {
		return groupRatios("gender", GENDER_PATH, GENDER_GROUPS, categoryCode, keyword, period, requestId);
	}

	/** 키워드 하나의 연령별 주별 지수({@code group} 10~60). 다른 구분 값은 뺀다. */
	public NaverResult<List<GroupPoint>> ageRatios(String categoryCode, String keyword, NaverPeriod period,
			String requestId) {
		return groupRatios("age", AGE_PATH, AGE_GROUPS, categoryCode, keyword, period, requestId);
	}

	private NaverResult<List<GroupPoint>> groupRatios(String api, String path, Set<String> allowedGroups,
			String categoryCode, String keyword, NaverPeriod period, String requestId) {
		NaverResult<JsonNode> response = post(api, path, new KeywordRequest(period.startDate().toString(),
				period.endDate().toString(), NaverPeriod.TIME_UNIT, categoryCode, keyword), requestId);
		if (!response.isOk()) {
			return NaverResult.failed(response.error());
		}
		JsonNode results = response.value().get("results");
		if (results == null || !results.isArray()) {
			return NaverHttp.malformed(api, requestId, "results is not an array");
		}
		List<GroupPoint> points = new ArrayList<>();
		for (JsonNode result : results) {
			JsonNode data = result.get("data");
			if (data == null || !data.isArray()) {
				return NaverHttp.malformed(api, requestId, "result has no data array");
			}
			for (JsonNode point : data) {
				JsonNode periodNode = point.get("period");
				JsonNode group = point.get("group");
				JsonNode ratio = point.get("ratio");
				if (!isDate(periodNode) || group == null || !group.isString() || !isRatio(ratio)) {
					return NaverHttp.malformed(api, requestId, "data point is not {period, group, ratio}");
				}
				// AI 트렌드 입력이 받는 구분 값만 넘긴다. 모르는 값이 섞이면 AI가 본문 전체를 400으로 거절한다.
				if (allowedGroups.contains(group.stringValue())) {
					points.add(new GroupPoint(periodNode.stringValue(), group.stringValue(), ratio.numberValue()));
				}
			}
		}
		return NaverResult.ok(points);
	}

	private NaverResult<JsonNode> post(String api, String path, Object body, String requestId) {
		if (!this.settings.isConfigured()) {
			logger.warn("Naver DataLab call skipped: api={} requestId={} reason=client id/secret not configured", api,
					requestId);
			return NaverResult.failed(NaverErrorCode.AUTH);
		}
		byte[] payload;
		try {
			payload = NaverHttp.JSON.writeValueAsBytes(body);
		}
		catch (JacksonException ex) {
			throw new IllegalArgumentException("request cannot be serialized: " + api);
		}
		return this.http.send(api, requestId, HttpMethod.POST, URI.create(this.settings.baseUrl() + path),
				(headers) -> {
					headers.set("X-NCP-APIGW-API-KEY-ID", this.settings.clientId());
					headers.set("X-NCP-APIGW-API-KEY", this.settings.clientSecret());
				}, payload);
	}

	/** 주별 지수 목록. 형식이 틀리면 {@code null}. */
	private static List<TrendPoint> trendPoints(JsonNode data) {
		if (data == null || !data.isArray()) {
			return null;
		}
		List<TrendPoint> points = new ArrayList<>();
		for (JsonNode point : data) {
			JsonNode period = point.get("period");
			JsonNode ratio = point.get("ratio");
			if (!isDate(period) || !isRatio(ratio)) {
				return null;
			}
			points.add(new TrendPoint(period.stringValue(), ratio.numberValue()));
		}
		return points;
	}

	private static boolean isDate(JsonNode node) {
		return node != null && node.isString() && DATE.matcher(node.stringValue()).matches();
	}

	private static boolean isRatio(JsonNode node) {
		return node != null && node.isNumber() && node.doubleValue() >= 0;
	}

	@JsonPropertyOrder({ "startDate", "endDate", "timeUnit", "category", "keyword" })
	private record KeywordsRequest(String startDate, String endDate, String timeUnit, String category,
			List<KeywordGroup> keyword) {

	}

	private record KeywordGroup(String name, List<String> param) {

	}

	@JsonPropertyOrder({ "startDate", "endDate", "timeUnit", "category", "keyword" })
	private record KeywordRequest(String startDate, String endDate, String timeUnit, String category, String keyword) {

	}

}
