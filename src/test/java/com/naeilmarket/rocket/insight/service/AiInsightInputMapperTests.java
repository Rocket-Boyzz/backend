package com.naeilmarket.rocket.insight.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.CategoryBaseline;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.CollectionInfo;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Core;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.GroupInterval;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Impression;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Interval;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Judgement;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.JudgementCard;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.KeyTargetGap;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.PeriodInterval;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Previous;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.PricePosition;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.PriceSurvey;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Proposed;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Range;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Sample;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.SegmentPoint;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.SegmentRatio;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Segments;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.TestProductsBaseline;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.TrendPoint;
import com.naeilmarket.rocket.dashboard.service.SmallSampleRule;
import com.naeilmarket.rocket.insight.dto.AiInsightInput;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * ROC-187 대시보드 지표 응답을 AI 입력({@code input}, ai#67 {@code docs/api/insight-input.md})으로 바꾸는 규칙을 DB 없이 본다. 이름 규칙(4절),
 * 값 규칙(5절), 판정 통과(6절). 요청 본문 전체와 대시보드와의 값 일치는 {@code InsightInputApiTests}가 본다.
 *
 * <p>
 * 이 동작의 TC 시나리오는 아직 {@code .feature}에 없다. 지표 이름 문자열은 명세와 맞는지 보려고 일부러 상수를 쓰지 않고 글자 그대로 적는다.
 */
class AiInsightInputMapperTests {

	private static final String CROSS = "·";

	private static final List<String> AGES = List.of("10대", "20대", "30대", "40대", "50대+");

	private static final List<String> GENDERS = List.of("여", "남");

	private static final LocalDate OCT_19 = LocalDate.of(2026, 10, 19);

	private static final LocalDate OCT_26 = LocalDate.of(2026, 10, 26);

	/** 가격 평가 분포(ROC-317)는 AI 입력에 넣지 않는다. 응답에 값이 있어도 입력이 같아야 하므로 값이 있는 분포를 싣는다. */
	private static final PriceSurvey PRICE_SURVEY = new PriceSurvey(10, 3, 5, 2, new BigDecimal("0.3"),
			new BigDecimal("0.5"), new BigDecimal("0.2"), true);

	private static final List<JudgementCard> JUDGEMENTS = List.of(
			new JudgementCard("sample", "표본 충분도", new Judgement("judgeable", "positive", "판정 가능"),
					"고른 기간의 고유 조회자 100명입니다."),
			new JudgementCard("trend", "기간 추이", new Judgement("insufficient", "neutral", "판정 보류"),
					"첫 주 또는 마지막 주의 고유 조회자가 30명 미만이라 판정하지 않습니다."),
			new JudgementCard("target", "핵심 타깃", new Judgement("none", "neutral", "후보 없음"), "후보가 없습니다."));

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final AiInsightInputMapper mapper = new AiInsightInputMapper(new SmallSampleRule(30));

	// ===== 바깥 필드 =====

	@Test
	@DisplayName("ROC-187: range는 대시보드 응답 range(주 단위 → \"주\", Asia/Seoul)이고 수집 기준·소표본 여부·소표본 기준 문장을 싣는다")
	void outerFieldsFollowDashboardResponse() {
		AiInsightInput input = map(response());

		assertThat(input.range().from()).isEqualTo("2026-10-20");
		assertThat(input.range().to()).isEqualTo("2026-11-02");
		assertThat(input.range().unitLabel()).isEqualTo("주");
		assertThat(input.range().timezone()).isEqualTo("Asia/Seoul");
		assertThat(input.collectionBasis()).isEqualTo("로그인한 소비자의 상세 조회·가상 구매");
		assertThat(input.smallSample()).isFalse();
		assertThat(input.smallSampleRule()).isEqualTo("고유 조회자 30명 미만");
	}

	@Test
	@DisplayName("ROC-187: 소표본 기준 문장의 숫자는 설정값으로 만든다")
	void smallSampleRuleUsesConfiguredThreshold() {
		AiInsightInputMapper custom = new AiInsightInputMapper(new SmallSampleRule(50));

		assertThat(custom.build(response().build()).smallSampleRule()).isEqualTo("고유 조회자 50명 미만");
	}

	@Test
	@DisplayName("ROC-187: 주 단위가 아닌 응답으로는 입력을 만들지 않는다(인사이트는 늘 주 단위)")
	void rejectsNonWeekUnit() {
		Fixture day = response().unit("day");

		assertThatIllegalStateException().isThrownBy(() -> map(day));
	}

	// ===== 상품 전체 =====

	@Test
	@DisplayName("ROC-187: 상품 전체 지표는 앞말 없이 이름만이고 전환율·구간은 퍼센트(×100)다")
	void wholeProductNames() {
		Map<String, BigDecimal> metrics = map(response()).metrics();

		assertThat(metrics.get("조회 수")).isEqualByComparingTo("130");
		assertThat(metrics.get("가상 구매 수")).isEqualByComparingTo("17");
		assertThat(metrics.get("고유 조회자 수")).isEqualByComparingTo("100");
		assertThat(metrics.get("고유 가상 구매자 수")).isEqualByComparingTo("15");
		assertThat(metrics.get("가상 구매 전환율(%)")).isEqualByComparingTo("15");
		assertThat(metrics.get("가상 구매 전환율 95% 구간 하한(%)")).isEqualByComparingTo("9.3");
		assertThat(metrics.get("가상 구매 전환율 95% 구간 상한(%)")).isEqualByComparingTo("23.3");
	}

	@Test
	@DisplayName("ROC-187: 비율은 대시보드 값 × 100이고 다시 반올림하지 않는다(0.153 → 15.3, 0.1 → 10, 1 → 100)")
	void percentIsTimes100WithoutRounding() {
		assertThat(percentOfOverall("0.153")).isEqualByComparingTo("15.3");
		assertThat(percentOfOverall("0.1")).isEqualByComparingTo("10");
		assertThat(percentOfOverall("1")).isEqualByComparingTo("100");
		assertThat(percentOfOverall("0.001")).isEqualByComparingTo("0.1");
		assertThat(percentOfOverall("0")).isEqualByComparingTo("0");
	}

	@Test
	@DisplayName("ROC-187: 비율은 JSON에서 지수 표기 없이 일반 숫자로 나간다(100, 0.1, 10)")
	void percentsSerializeWithoutExponent() throws Exception {
		AiInsightInput input = map(response().conversionRate("1").overallInterval("0.001", "0.1"));

		String json = JSON.writeValueAsString(input);

		assertThat(json).doesNotContainPattern(":-?[0-9.]+[eE][+-]?[0-9]");
		JsonNode metrics = JSON.readTree(json).get("metrics");
		assertThat(metrics.get("가상 구매 전환율(%)").asString()).isEqualTo("100");
		assertThat(metrics.get("가상 구매 전환율 95% 구간 하한(%)").asString()).isEqualTo("0.1");
		assertThat(metrics.get("가상 구매 전환율 95% 구간 상한(%)").asString()).isEqualTo("10");
	}

	@Test
	@DisplayName("ROC-187: 소수 자릿수가 음수인 값(2E+1)도 ×100 뒤 JSON에서 지수 표기 없이 2000으로 나간다")
	void negativeScaleValueIsWrittenWithoutExponent() throws Exception {
		// 대시보드 값은 ConversionRate가 지수 표기를 막아 주지만, 변환이 곱셈(multiply)으로 바뀌면 2.00E+3이 되므로 이 변환 자체를 따로 본다.
		PricePosition position = new PricePosition(new BigDecimal("2E+1"), 1863, 1370, 1888, 2083, "g");

		AiInsightInput input = map(response().pricePosition(position));

		assertThat(input.metrics().get("카테고리 중앙값 대비 가격 차이(%)")).isEqualByComparingTo("2000");
		String json = JSON.writeValueAsString(input);
		assertThat(json).doesNotContainPattern(":-?[0-9.]+[eE][+-]?[0-9]");
		assertThat(JSON.readTree(json).get("metrics").get("카테고리 중앙값 대비 가격 차이(%)").asString()).isEqualTo("2000");
	}

	@Test
	@DisplayName("ROC-187: 조회자·구매자 0명이어도 개수 키는 0으로 넣는다(조회 수·가상 구매 수 포함)")
	void zeroCountsAreIncluded() {
		Fixture zero = response().core(new Core(0, 0, 0, 0, true)).conversionRate(null).overallInterval(null, null);

		Map<String, BigDecimal> metrics = map(zero).metrics();

		assertThat(metrics.get("조회 수")).isEqualByComparingTo("0");
		assertThat(metrics.get("가상 구매 수")).isEqualByComparingTo("0");
		assertThat(metrics.get("고유 조회자 수")).isEqualByComparingTo("0");
		assertThat(metrics.get("고유 가상 구매자 수")).isEqualByComparingTo("0");
		assertThat(metrics).doesNotContainKeys("가상 구매 전환율(%)", "가상 구매 전환율 95% 구간 하한(%)",
				"가상 구매 전환율 95% 구간 상한(%)");
	}

	// ===== 추이 칸 =====

	@Test
	@DisplayName("ROC-187: 추이 칸은 \"{칸 시작일} 주 {지표}\"이고 조회 수·가상 구매 수·전환율·구간까지 싣는다(고유 가상 구매자는 trend.uniqueBuyers 그대로)")
	void trendCellNames() {
		Map<String, BigDecimal> metrics = map(response()).metrics();

		assertThat(metrics.get("2026-10-19 주 조회 수")).isEqualByComparingTo("40");
		assertThat(metrics.get("2026-10-19 주 가상 구매 수")).isEqualByComparingTo("5");
		assertThat(metrics.get("2026-10-19 주 고유 조회자 수")).isEqualByComparingTo("32");
		assertThat(metrics.get("2026-10-19 주 고유 가상 구매자 수")).isEqualByComparingTo("4");
		assertThat(metrics.get("2026-10-19 주 가상 구매 전환율(%)")).isEqualByComparingTo("12.5");
		assertThat(metrics.get("2026-10-19 주 가상 구매 전환율 95% 구간 하한(%)")).isEqualByComparingTo("5");
		assertThat(metrics.get("2026-10-19 주 가상 구매 전환율 95% 구간 상한(%)")).isEqualByComparingTo("28.1");
	}

	@Test
	@DisplayName("ROC-187: 조회자 0명인 추이 칸은 전환율·구간 키를 넣지 않고 개수만 0으로 넣는다")
	void zeroViewerTrendCellOmitsRateAndInterval() {
		Map<String, BigDecimal> metrics = map(response()).metrics();

		assertThat(metrics.get("2026-10-26 주 조회 수")).isEqualByComparingTo("0");
		assertThat(metrics.get("2026-10-26 주 가상 구매 수")).isEqualByComparingTo("0");
		assertThat(metrics.get("2026-10-26 주 고유 조회자 수")).isEqualByComparingTo("0");
		assertThat(metrics.get("2026-10-26 주 고유 가상 구매자 수")).isEqualByComparingTo("0");
		assertThat(metrics.keySet()).noneMatch((name) -> name.startsWith("2026-10-26 주 가상 구매 전환율"));
	}

	// ===== 고객군 =====

	@Test
	@DisplayName("ROC-187: 연령대·성별·연령대×성별 앞말과 지표 범위(교차 칸은 구간 없음, 고객군에는 조회 수·가상 구매 수 없음)")
	void segmentNamesAndMetricsPerAxis() {
		Map<String, BigDecimal> metrics = map(response()).metrics();

		assertThat(metrics.get("연령대 20대 고유 조회자 수")).isEqualByComparingTo("40");
		assertThat(metrics.get("연령대 20대 고유 가상 구매자 수")).isEqualByComparingTo("8");
		assertThat(metrics.get("성별 여 고유 조회자 수")).isEqualByComparingTo("70");
		assertThat(metrics.get("연령대·성별 20대·여 고유 조회자 수")).isEqualByComparingTo("24");
		assertThat(metrics.get("연령대·성별 20대·여 고유 가상 구매자 수")).isEqualByComparingTo("6");
		assertThat(metrics.get("연령대 20대 가상 구매 전환율(%)")).isEqualByComparingTo("20");
		assertThat(metrics.get("연령대 20대 가상 구매 전환율 95% 구간 하한(%)")).isEqualByComparingTo("10.5");
		assertThat(metrics.get("연령대 20대 가상 구매 전환율 95% 구간 상한(%)")).isEqualByComparingTo("34.8");
		assertThat(metrics.get("성별 여 가상 구매 전환율 95% 구간 하한(%)")).isEqualByComparingTo("20");
		assertThat(metrics.get("연령대·성별 20대·여 가상 구매 전환율(%)")).isEqualByComparingTo("25");
		assertThat(metrics.keySet()).noneMatch((name) -> name.startsWith("연령대·성별") && name.contains("95% 구간"))
			.noneMatch((name) -> (name.startsWith("연령대 ") || name.startsWith("성별 ") || name.startsWith("연령대·성별 "))
					&& (name.endsWith(" 조회 수") || name.endsWith(" 가상 구매 수")));
		assertThat(metrics.keySet().stream().filter((name) -> name.startsWith("연령대 ") && name.endsWith("고유 조회자 수")))
			.hasSize(5);
		assertThat(metrics.keySet().stream().filter((name) -> name.startsWith("성별 ") && name.endsWith("고유 조회자 수")))
			.hasSize(2);
		assertThat(metrics.keySet().stream().filter((name) -> name.startsWith("연령대·성별 ") && name.endsWith("고유 조회자 수")))
			.hasSize(10);
	}

	@Test
	@DisplayName("ROC-187: 조회자 0명 고객군은 전환율·구간 키가 없고 개수 키는 0 그대로 있다")
	void zeroViewerSegmentOmitsRateAndInterval() {
		Map<String, BigDecimal> metrics = map(response()).metrics();

		assertThat(metrics.get("연령대 10대 고유 조회자 수")).isEqualByComparingTo("0");
		assertThat(metrics.get("연령대 10대 고유 가상 구매자 수")).isEqualByComparingTo("0");
		assertThat(metrics.get("연령대·성별 10대·여 고유 조회자 수")).isEqualByComparingTo("0");
		assertThat(metrics.keySet()).noneMatch((name) -> name.startsWith("연령대 10대 가상 구매 전환율"))
			.noneMatch((name) -> name.startsWith("연령대·성별 10대·여 가상 구매 전환율"));
	}

	// ===== ROC-212 고객군 비교값(공통 ADR-058 제안) =====

	@Test
	@DisplayName("ROC-212: 전체 대비 배수는 \"{앞말} 전체 대비 배수(배)\"이고 대시보드 값 그대로다(× 100 하지 않는다). 값이 없는 칸은 키를 넣지 않는다")
	void segmentRatioNames() {
		Map<String, BigDecimal> metrics = map(response()).metrics();

		assertThat(metrics.get("연령대 20대 전체 대비 배수(배)")).isEqualByComparingTo("1.22");
		assertThat(metrics.get("성별 여 전체 대비 배수(배)")).isEqualByComparingTo("1.1");
		assertThat(metrics.get("연령대·성별 20대·여 전체 대비 배수(배)")).isEqualByComparingTo("1.5");
		// 값이 없는(null) 14칸은 키가 없다. null도 0도 넣지 않는다
		assertThat(metrics.keySet().stream().filter((name) -> name.endsWith("전체 대비 배수(배)"))).hasSize(3);
	}

	@Test
	@DisplayName("ROC-212: 구매자 0명이라 배수가 0인 칸은 0으로 싣고, 값이 없는 것(null)과 다르다")
	void zeroRatioIsKept() {
		Fixture fixture = response().segmentRatios(ratiosOf(fullSegments(), Map.of("20대", "0", "여", "10")));

		Map<String, BigDecimal> metrics = map(fixture).metrics();

		assertThat(metrics).containsKey("연령대 20대 전체 대비 배수(배)");
		assertThat(metrics.get("연령대 20대 전체 대비 배수(배)")).isEqualByComparingTo("0");
		assertThat(metrics.get("성별 여 전체 대비 배수(배)")).isEqualByComparingTo("10");
		assertThat(metrics.keySet()).doesNotContain("연령대·성별 20대·여 전체 대비 배수(배)");
	}

	@Test
	@DisplayName("ROC-212: 배수는 JSON에서 지수 표기 없이 일반 숫자로 나간다(1.22, 10, 0)")
	void segmentRatiosSerializeWithoutExponent() throws Exception {
		Fixture fixture = response().segmentRatios(ratiosOf(fullSegments(), Map.of("20대", "1.22", "여", "10", "30대", "0")));

		String json = JSON.writeValueAsString(map(fixture));

		assertThat(json).doesNotContainPattern(":-?[0-9.]+[eE][+-]?[0-9]");
		JsonNode metrics = JSON.readTree(json).get("metrics");
		assertThat(metrics.get("연령대 20대 전체 대비 배수(배)").asString()).isEqualTo("1.22");
		assertThat(metrics.get("성별 여 전체 대비 배수(배)").asString()).isEqualTo("10");
		assertThat(metrics.get("연령대 30대 전체 대비 배수(배)").asString()).isEqualTo("0");
	}

	@Test
	@DisplayName("ROC-212: 배수 키는 그 칸의 전환율·구간 바로 뒤, 다음 칸 앞에 놓인다(교차 칸은 전환율 바로 뒤)")
	void segmentRatioOrder() {
		List<String> names = new ArrayList<>(map(response()).metrics().keySet());

		assertThat(names.indexOf("연령대 20대 가상 구매 전환율 95% 구간 상한(%)"))
			.isLessThan(names.indexOf("연령대 20대 전체 대비 배수(배)"));
		assertThat(names.indexOf("연령대 20대 전체 대비 배수(배)")).isLessThan(names.indexOf("연령대 30대 고유 조회자 수"));
		assertThat(names.indexOf("성별 여 가상 구매 전환율 95% 구간 상한(%)"))
			.isLessThan(names.indexOf("성별 여 전체 대비 배수(배)"));
		assertThat(names.indexOf("성별 여 전체 대비 배수(배)")).isLessThan(names.indexOf("성별 남 고유 조회자 수"));
		assertThat(names.indexOf("연령대·성별 20대·여 가상 구매 전환율(%)"))
			.isLessThan(names.indexOf("연령대·성별 20대·여 전체 대비 배수(배)"));
		assertThat(names.indexOf("연령대·성별 20대·여 전체 대비 배수(배)"))
			.isLessThan(names.indexOf("연령대·성별 20대·남 고유 조회자 수"));
	}

	@Test
	@DisplayName("ROC-212: 1·2위 차이는 \"핵심 타깃 1·2위 전환율 차이(%p)\"로 × 100 해서 싣고, 판정 코드는 input.keyTargetGap.code에 싣는다")
	void keyTargetGapIsMappedWithCodeAndPercentPoint() {
		Fixture fixture = response().keyTargetGap(new KeyTargetGap("20대", "여", new BigDecimal("0.001"), "close"));

		AiInsightInput input = map(fixture);

		// 손계산: 0.542 − 0.541 = 0.001 → × 100 = 0.1(%p)
		assertThat(input.metrics().get("핵심 타깃 1·2위 전환율 차이(%p)")).isEqualByComparingTo("0.1");
		assertThat(input.keyTargetGap()).isEqualTo(new AiInsightInput.KeyTargetGap("close"));
	}

	@Test
	@DisplayName("ROC-212: 1·2위 차이는 0.1%p, 1%p, 10%p, 0%p, 100%p가 지수 표기 없이 나가고 코드는 근소·차이 있음 그대로다")
	void keyTargetGapValuesSerialize() throws Exception {
		String[][] cases = { { "0.001", "0.1", "close" }, { "0.01", "1", "distinct" }, { "0.1", "10", "distinct" },
				{ "0", "0", "close" }, { "1", "100", "distinct" }, { "0.009", "0.9", "close" } };
		for (String[] testCase : cases) {
			Fixture fixture = response()
				.keyTargetGap(new KeyTargetGap("20대", "여", new BigDecimal(testCase[0]), testCase[2]));

			String json = JSON.writeValueAsString(map(fixture));

			assertThat(json).doesNotContainPattern(":-?[0-9.]+[eE][+-]?[0-9]");
			JsonNode tree = JSON.readTree(json);
			assertThat(tree.get("metrics").get("핵심 타깃 1·2위 전환율 차이(%p)").asString()).as(testCase[0]).isEqualTo(testCase[1]);
			assertThat(tree.get("keyTargetGap").get("code").asString()).isEqualTo(testCase[2]);
		}
	}

	@Test
	@DisplayName("ROC-212: 1·2위 차이 키는 마지막 고객군 지표 뒤에 놓이고, keyTargetGap은 code만 가진다")
	void keyTargetGapPlacementAndShape() throws Exception {
		Fixture fixture = response().keyTargetGap(new KeyTargetGap("20대", "여", new BigDecimal("0.05"), "distinct"));

		AiInsightInput input = map(fixture);

		List<String> names = new ArrayList<>(input.metrics().keySet());
		assertThat(names.get(names.size() - 1)).isEqualTo("핵심 타깃 1·2위 전환율 차이(%p)");
		JsonNode tree = JSON.readTree(JSON.writeValueAsString(input));
		assertThat(tree.propertyNames()).containsExactlyInAnyOrder("range", "collectionBasis", "smallSampleRule",
				"smallSample", "metrics", "smallSampleGroups", "keyTargetGroups", "keyTargetGap", "judgements");
		assertThat(tree.get("keyTargetGap").propertyNames()).containsExactly("code");
		// 이름(first·second)과 차이 값은 input.keyTargetGap에 넣지 않는다(차이는 metrics, 이름은 keyTargetGroups)
		assertThat(JSON.writeValueAsString(input.keyTargetGap())).isEqualTo("{\"code\":\"distinct\"}");
	}

	@Test
	@DisplayName("ROC-212: 1·2위 차이가 없으면(후보 2개 미만) 지표 키도 input.keyTargetGap 키도 넣지 않는다(null도 0도 아니다)")
	void noKeyTargetGapOmitsBothKeys() throws Exception {
		AiInsightInput input = map(response());

		assertThat(input.keyTargetGap()).isNull();
		assertThat(input.metrics().keySet()).doesNotContain("핵심 타깃 1·2위 전환율 차이(%p)");
		String json = JSON.writeValueAsString(input);
		assertThat(json).doesNotContain("keyTargetGap").doesNotContain("전환율 차이(%p)");
	}

	@Test
	@DisplayName("ROC-212: keyTargetGroups는 대시보드가 정한 순서(전환율 높은 순)를 그대로 지키고 다시 정렬하지 않는다")
	void keyTargetGroupsKeepDashboardOrder() {
		Fixture fixture = response().keyTargetGroups(List.of("여", "20대" + CROSS + "여", "20대"));

		assertThat(map(fixture).keyTargetGroups()).containsExactly("성별 여", "연령대·성별 20대·여", "연령대 20대");
	}

	@Test
	@DisplayName("ROC-212: 대시보드에 배수 칸이 없으면(고객군 칸이 비었을 때) 배수 키를 넣지 않는다")
	void noRatiosOmitsKeys() {
		Fixture fixture = response().segmentRatios(List.of());

		assertThat(map(fixture).metrics().keySet()).noneMatch((name) -> name.endsWith("전체 대비 배수(배)"));
	}

	// ===== 노출·가격·카테고리 비교 =====

	@Test
	@DisplayName("ROC-187: 노출이 없으면(impression null) 고유 노출자 수·노출 대비 조회율 키를 넣지 않는다")
	void nullImpressionOmitsKeys() {
		assertThat(map(response()).metrics()).doesNotContainKeys("고유 노출자 수", "노출 대비 조회율(%)");
	}

	@Test
	@DisplayName("ROC-187: 노출이 있으면 고유 노출자 수와 노출 대비 조회율(%)을 싣는다")
	void impressionKeys() {
		Map<String, BigDecimal> metrics = map(response().impression(new Impression(250, new BigDecimal("0.4"))))
			.metrics();

		assertThat(metrics.get("고유 노출자 수")).isEqualByComparingTo("250");
		assertThat(metrics.get("노출 대비 조회율(%)")).isEqualByComparingTo("40");
	}

	@Test
	@DisplayName("ROC-187: 가격 위치가 없으면(pricePosition null) 가격 지표를 넣지 않는다")
	void nullPricePositionOmitsKeys() {
		assertThat(map(response()).metrics().keySet()).noneMatch((name) -> name.contains("가격"));
	}

	@Test
	@DisplayName("ROC-187: 가격 지표 5개는 100{단위}당 이름이고 diffRate는 ×100(음수·100 초과 가능)이다")
	void pricePositionKeys() {
		PricePosition position = new PricePosition(new BigDecimal("0.118"), 1863, 1370, 1888, 2083, "g");
		Map<String, BigDecimal> metrics = map(response().pricePosition(position)).metrics();

		assertThat(metrics.get("테스트 상품 100g당 가격(원)")).isEqualByComparingTo("2083");
		assertThat(metrics.get("카테고리 100g당 가격 중앙값(원)")).isEqualByComparingTo("1863");
		assertThat(metrics.get("카테고리 100g당 가격 25% 값(원)")).isEqualByComparingTo("1370");
		assertThat(metrics.get("카테고리 100g당 가격 75% 값(원)")).isEqualByComparingTo("1888");
		assertThat(metrics.get("카테고리 중앙값 대비 가격 차이(%)")).isEqualByComparingTo("11.8");
		assertThat(metrics.keySet().stream().filter((name) -> name.contains("가격"))).hasSize(5);

		for (String[] sample : new String[][] { { "-0.05", "-5" }, { "2", "200" }, { "3.2", "320" } }) {
			PricePosition other = new PricePosition(new BigDecimal(sample[0]), 1000, 900, 1100, 900, "ml");
			Map<String, BigDecimal> otherMetrics = map(response().pricePosition(other)).metrics();
			assertThat(otherMetrics.get("카테고리 중앙값 대비 가격 차이(%)")).isEqualByComparingTo(sample[1]);
			assertThat(otherMetrics).containsKey("테스트 상품 100ml당 가격(원)");
		}
	}

	@Test
	@DisplayName("ROC-199: 카테고리 비교가 없으면(categoryBaseline null) 비교 지표 2개 키를 넣지 않는다")
	void nullCategoryBaselineOmitsKeys() {
		PricePosition position = new PricePosition(new BigDecimal("0.118"), 1863, 1370, 1888, 2083, "g");

		assertThat(map(response().pricePosition(position)).metrics().keySet())
			.doesNotContain("같은 카테고리 기존 상품 평균 가상 구매 전환율(%)", "기존 상품 대비 상대 반응(배)");
	}

	@Test
	@DisplayName("ROC-199: 카테고리 비교 지표 2개는 ai 명세 이름 그대로이고, 전환율은 × 100(다시 반올림하지 않음), 배는 대시보드 값 그대로다(× 100 하지 않는다)")
	void categoryBaselineKeys() {
		Map<String, BigDecimal> metrics = map(response().categoryBaseline(baseline("0.2", "1.25"))).metrics();

		assertThat(metrics.get("같은 카테고리 기존 상품 평균 가상 구매 전환율(%)")).isEqualByComparingTo("20");
		assertThat(metrics.get("기존 상품 대비 상대 반응(배)")).isEqualByComparingTo("1.25");
		assertThat(metrics.keySet().stream().filter((name) -> name.contains("기존 상품"))).hasSize(2);
		// 소수 셋째 자리 전환율은 자리만 옮긴다(0.103 → 10.3), 배는 둘째 자리 그대로(0.63)
		Map<String, BigDecimal> other = map(response().categoryBaseline(baseline("0.103", "0.63"))).metrics();
		assertThat(other.get("같은 카테고리 기존 상품 평균 가상 구매 전환율(%)")).isEqualByComparingTo("10.3");
		assertThat(other.get("기존 상품 대비 상대 반응(배)")).isEqualByComparingTo("0.63");
	}

	@Test
	@DisplayName("ROC-199: 기존 평균이 없거나(조회자 0명) ratio가 없으면 그 키만 넣지 않는다. null도 0도 넣지 않는다")
	void categoryBaselineOmitsMissingValues() {
		Map<String, BigDecimal> noAverage = map(response().categoryBaseline(baseline(null, null))).metrics();
		Map<String, BigDecimal> noRatio = map(response().categoryBaseline(baseline("0.5", null))).metrics();

		assertThat(noAverage.keySet()).doesNotContain("같은 카테고리 기존 상품 평균 가상 구매 전환율(%)",
				"기존 상품 대비 상대 반응(배)");
		assertThat(noRatio).containsKey("같은 카테고리 기존 상품 평균 가상 구매 전환율(%)")
			.doesNotContainKey("기존 상품 대비 상대 반응(배)");
		assertThat(noRatio.get("같은 카테고리 기존 상품 평균 가상 구매 전환율(%)")).isEqualByComparingTo("50");
	}

	@Test
	@DisplayName("ROC-235: 카테고리 이름·구간·testProducts 객체는 input에 넣지 않는다. 같은 카테고리 키는 기존 평균 1개와 다른 테스트 상품 평균 2개뿐이다")
	void testProductsAreSentOnlyAsTwoMetrics() throws Exception {
		AiInsightInput input = map(response().categoryBaseline(withTestProducts("0.3", 50)));
		String json = JSON.writeValueAsString(input);

		assertThat(input.metrics().keySet().stream().filter((name) -> name.contains("카테고리"))).containsExactly(
				"같은 카테고리 기존 상품 평균 가상 구매 전환율(%)", "같은 카테고리 다른 테스트 상품 평균 가상 구매 전환율(%)",
				"같은 카테고리 다른 테스트 상품 평균 고유 조회자 수");
		assertThat(json).doesNotContain("파이/케익").doesNotContain("testProducts").doesNotContain("categoryName");
	}

	@Test
	@DisplayName("ROC-235: 다른 테스트 상품 평균 2개는 전환율 × 100(0.239 → 23.9, 0.15 → 15), 조회자 수는 그대로이고 기존 카테고리 비교 키 바로 뒤에 놓인다")
	void testProductsKeysFollowExistingCategoryKeys() {
		Map<String, BigDecimal> metrics = map(response().categoryBaseline(withTestProducts("0.239", 52))).metrics();

		assertThat(metrics.get("같은 카테고리 다른 테스트 상품 평균 가상 구매 전환율(%)")).isEqualByComparingTo("23.9");
		assertThat(metrics.get("같은 카테고리 다른 테스트 상품 평균 고유 조회자 수")).isEqualByComparingTo("52");
		assertThat(map(response().categoryBaseline(withTestProducts("0.15", 7))).metrics()
			.get("같은 카테고리 다른 테스트 상품 평균 가상 구매 전환율(%)")).isEqualByComparingTo("15");

		List<String> names = new ArrayList<>(metrics.keySet());
		int relative = names.indexOf("기존 상품 대비 상대 반응(배)");
		assertThat(relative).isGreaterThanOrEqualTo(0);
		assertThat(names.indexOf("같은 카테고리 다른 테스트 상품 평균 가상 구매 전환율(%)")).isEqualTo(relative + 1);
		assertThat(names.indexOf("같은 카테고리 다른 테스트 상품 평균 고유 조회자 수")).isEqualTo(relative + 2);
		// 정수로 나가므로 지수 표기가 없다
		assertThat(metrics.get("같은 카테고리 다른 테스트 상품 평균 고유 조회자 수").toPlainString()).isEqualTo("52");
	}

	@Test
	@DisplayName("ROC-235: testProducts가 null(다른 기업 2곳 미만)이면 두 키 모두 넣지 않는다. 기존 카테고리 비교 키는 그대로다")
	void nullTestProductsOmitsBothKeys() {
		Map<String, BigDecimal> metrics = map(response().categoryBaseline(baseline("0.2", "1.25"))).metrics();

		assertThat(metrics.keySet()).doesNotContain("같은 카테고리 다른 테스트 상품 평균 가상 구매 전환율(%)",
				"같은 카테고리 다른 테스트 상품 평균 고유 조회자 수");
		assertThat(metrics.keySet()).contains("같은 카테고리 기존 상품 평균 가상 구매 전환율(%)", "기존 상품 대비 상대 반응(배)");
	}

	@Test
	@DisplayName("ROC-235: categoryBaseline 자체가 null이면 다른 테스트 상품 평균 키도 넣지 않는다")
	void nullCategoryBaselineOmitsTestProductsKeys() {
		assertThat(map(response()).metrics().keySet()).noneMatch((name) -> name.contains("다른 테스트 상품"));
	}

	@Test
	@DisplayName("ROC-235: testProducts가 있고 전환율만 null(조회자 합 0)이면 전환율 키만 빼고 조회자 수 키는 0으로 넣는다")
	void testProductsWithoutRateKeepsViewerCount() {
		Map<String, BigDecimal> metrics = map(response().categoryBaseline(withTestProducts(null, 0))).metrics();

		assertThat(metrics.keySet()).doesNotContain("같은 카테고리 다른 테스트 상품 평균 가상 구매 전환율(%)");
		assertThat(metrics).containsKey("같은 카테고리 다른 테스트 상품 평균 고유 조회자 수");
		assertThat(metrics.get("같은 카테고리 다른 테스트 상품 평균 고유 조회자 수")).isEqualByComparingTo("0");
	}

	@Test
	@DisplayName("ROC-235: 다른 테스트 상품 평균의 95% 구간과 소표본 여부는 input에 싣지 않는다(smallSampleGroups에도 넣지 않는다)")
	void testProductsIntervalAndSmallSampleAreNotSent() {
		// 구간 0.111~0.999, 소표본 true. 입력 어디에도 이 값이 나오면 안 된다
		TestProductsBaseline tests = new TestProductsBaseline(new BigDecimal("0.3"),
				new Interval(new BigDecimal("0.111"), new BigDecimal("0.999")), 5, true);
		CategoryBaseline withTests = new CategoryBaseline("파이/케익", new BigDecimal("0.2"), null, 100, false,
				new BigDecimal("1.25"), new Judgement("higher", "positive", "높음"), tests);

		AiInsightInput input = map(response().categoryBaseline(withTests));

		assertThat(input.metrics().keySet()).noneMatch((name) -> name.contains("다른 테스트 상품") && name.contains("구간"));
		assertThat(input.metrics().values()).noneMatch((value) -> value.compareTo(new BigDecimal("11.1")) == 0
				|| value.compareTo(new BigDecimal("99.9")) == 0);
		assertThat(input.smallSampleGroups()).noneMatch((name) -> name.contains("테스트 상품"));
	}

	private static CategoryBaseline withTestProducts(String rate, long uniqueViewers) {
		TestProductsBaseline tests = new TestProductsBaseline((rate != null) ? new BigDecimal(rate) : null,
				new Interval(new BigDecimal("0.184"), new BigDecimal("0.449")), uniqueViewers, false);
		return new CategoryBaseline("파이/케익", new BigDecimal("0.2"),
				new Interval(new BigDecimal("0.133"), new BigDecimal("0.289")), 100, false, new BigDecimal("1.25"),
				new Judgement("higher", "positive", "높음"), tests);
	}

	private static CategoryBaseline baseline(String rate, String ratio) {
		return new CategoryBaseline("파이/케익", (rate != null) ? new BigDecimal(rate) : null, null,
				(rate != null) ? 100 : 0, rate == null, (ratio != null) ? new BigDecimal(ratio) : null,
				new Judgement("insufficient", "neutral", "판정 보류"), null);
	}

	// ===== 순서·제외 =====

	@Test
	@DisplayName("ROC-187: 지표 순서는 정해져 있다(상품 전체 → 추이 → 연령대 → 성별 → 연령대×성별) - 같은 입력은 같은 순서")
	void metricOrderIsDeterministic() {
		List<String> first = new ArrayList<>(map(response()).metrics().keySet());
		List<String> second = new ArrayList<>(map(response()).metrics().keySet());

		assertThat(first).isEqualTo(second);
		assertThat(first.get(0)).isEqualTo("조회 수");
		assertThat(first.indexOf("가상 구매 전환율(%)")).isLessThan(first.indexOf("2026-10-19 주 조회 수"));
		assertThat(first.indexOf("2026-10-26 주 고유 가상 구매자 수")).isLessThan(first.indexOf("연령대 10대 고유 조회자 수"));
		assertThat(first.indexOf("연령대 50대+ 고유 가상 구매자 수")).isLessThan(first.indexOf("성별 여 고유 조회자 수"));
		assertThat(first.indexOf("성별 남 고유 가상 구매자 수")).isLessThan(first.indexOf("연령대·성별 10대·여 고유 조회자 수"));
	}

	@Test
	@DisplayName("ROC-187: input에는 명세의 8개 필드만 있다(후보가 2개 미만이면 keyTargetGap도 키가 없다. previous·trend.days·상품 ID·상품명 같은 값은 없다)")
	void inputHasOnlySpecFields() throws Exception {
		String json = JSON.writeValueAsString(map(response()));

		JsonNode tree = JSON.readTree(json);
		assertThat(tree.propertyNames()).containsExactlyInAnyOrder("range", "collectionBasis", "smallSampleRule",
				"smallSample", "metrics", "smallSampleGroups", "keyTargetGroups", "judgements");
		assertThat(tree.get("range").propertyNames()).containsExactlyInAnyOrder("from", "to", "unitLabel", "timezone");
		assertThat(json).doesNotContain("previous").doesNotContain("days");
	}

	// ===== 소표본·핵심 타깃 고객군 =====

	@Test
	@DisplayName("ROC-187: smallSampleGroups는 소표본 칸의 이름을 앞말과 함께 모은다(0명 칸·교차 칸 포함, 연령대 → 성별 → 교차 순서)")
	void smallSampleGroupsHavePrefixes() {
		Fixture fixture = response().segments(segments(
				List.of(cell("10대", 0, 0, null, true), cell("20대", 40, 8, "0.2", false),
						cell("30대", 29, 3, "0.103", true), cell("40대", 31, 2, "0.065", false),
						cell("50대+", 0, 0, null, true)),
				List.of(cell("여", 70, 14, "0.2", false), cell("남", 10, 1, "0.1", true)),
				List.of(cell("10대" + CROSS + "여", 0, 0, null, true), cell("20대" + CROSS + "여", 24, 6, "0.25", true),
						cell("20대" + CROSS + "남", 16, 2, "0.125", true))));

		List<String> groups = map(fixture).smallSampleGroups();

		assertThat(groups).containsExactly("연령대 10대", "연령대 30대", "연령대 50대+", "성별 남", "연령대·성별 10대·여",
				"연령대·성별 20대·여", "연령대·성별 20대·남");
	}

	@Test
	@DisplayName("ROC-187: 소표본 칸이 없으면 smallSampleGroups는 빈 배열이다")
	void noSmallSampleGroups() {
		Fixture fixture = response().segments(segments(List.of(cell("20대", 40, 8, "0.2", false)),
				List.of(cell("여", 70, 14, "0.2", false)), List.of(cell("20대" + CROSS + "여", 40, 8, "0.2", false))));

		assertThat(map(fixture).smallSampleGroups()).isEmpty();
	}

	@Test
	@DisplayName("ROC-187: keyTargetGroups는 proposed.keyTargetGroups 이름에 칸이 속한 축의 앞말을 붙인다")
	void keyTargetGroupsHavePrefixes() {
		Fixture fixture = response().keyTargetGroups(List.of("20대", "여", "20대" + CROSS + "여"));

		assertThat(map(fixture).keyTargetGroups()).containsExactly("연령대 20대", "성별 여", "연령대·성별 20대·여");
	}

	@Test
	@DisplayName("ROC-187: 후보가 없으면 keyTargetGroups는 빈 배열이다")
	void noKeyTargetGroups() {
		assertThat(map(response()).keyTargetGroups()).isEmpty();
	}

	@Test
	@DisplayName("ROC-187: 어느 축의 칸과도 맞지 않는 핵심 타깃 이름은 짐작하지 않고 실패한다")
	void unmatchedKeyTargetGroupFails() {
		Fixture fixture = response().keyTargetGroups(List.of("60대"));

		assertThatIllegalStateException().isThrownBy(() -> map(fixture));
	}

	// ===== 판정 =====

	@Test
	@DisplayName("ROC-187: judgements는 proposed.judgements를 바꾸지 않고 그대로 넣는다({ key, label, judgement{code,tone,label}, basis })")
	void judgementsPassThrough() throws Exception {
		AiInsightInput input = map(response());

		assertThat(input.judgements()).isEqualTo(JUDGEMENTS);
		JsonNode first = JSON.readTree(JSON.writeValueAsString(input)).get("judgements").get(0);
		assertThat(first.propertyNames()).containsExactlyInAnyOrder("key", "label", "judgement", "basis");
		assertThat(first.get("judgement").propertyNames()).containsExactlyInAnyOrder("code", "tone", "label");
	}

	// ===== 준비 =====

	private AiInsightInput map(Fixture fixture) {
		return this.mapper.build(fixture.build());
	}

	private BigDecimal percentOfOverall(String rate) {
		return map(response().conversionRate(rate)).metrics().get("가상 구매 전환율(%)");
	}

	private static SegmentPoint cell(String group, long viewers, long buyers, String rate, boolean smallSample) {
		return new SegmentPoint(group, viewers, buyers, (rate != null) ? new BigDecimal(rate) : null, smallSample);
	}

	private static Segments segments(List<SegmentPoint> ageGroup, List<SegmentPoint> gender,
			List<SegmentPoint> cross) {
		return new Segments(ageGroup, gender, cross);
	}

	/** 5·2·10칸 고객군. 이름 순서는 응답과 같고, 아래 몇 칸만 값이 있다. */
	private static Segments fullSegments() {
		List<SegmentPoint> ages = new ArrayList<>();
		List<SegmentPoint> crosses = new ArrayList<>();
		for (String group : AGES) {
			ages.add("20대".equals(group) ? cell(group, 40, 8, "0.2", false) : cell(group, 0, 0, null, true));
			for (String gender : GENDERS) {
				String name = group + CROSS + gender;
				crosses.add(("20대" + CROSS + "여").equals(name) ? cell(name, 24, 6, "0.25", true)
						: cell(name, 0, 0, null, true));
			}
		}
		List<SegmentPoint> genders = List.of(cell("여", 70, 14, "0.2", false), cell("남", 30, 1, "0.033", false));
		return segments(ages, genders, crosses);
	}

	/** 기본 응답의 배수: 20대 1.22배, 여 1.1배, 20대·여 1.5배만 값이 있고 나머지 칸은 값이 없다(null). 17칸 순서는 응답 {@code segments}와 같다. */
	private static List<SegmentRatio> defaultRatios(Segments segments) {
		return ratiosOf(segments, Map.of("20대", "1.22", "여", "1.1", "20대" + CROSS + "여", "1.5"));
	}

	/** 연령대 → 성별 → 교차 순서로 칸마다 {@code values}에 있는 배수를 싣고 없으면 null을 싣는다. */
	private static List<SegmentRatio> ratiosOf(Segments segments, Map<String, String> values) {
		List<SegmentRatio> ratios = new ArrayList<>();
		for (List<SegmentPoint> axis : List.of(segments.ageGroup(), segments.gender(), segments.ageGroupGender())) {
			for (SegmentPoint cell : axis) {
				String value = values.get(cell.group());
				ratios.add(new SegmentRatio(cell.group(), (value != null) ? new BigDecimal(value) : null));
			}
		}
		return ratios;
	}

	/** 명세 3절의 예와 비슷한 응답. 바꿀 값만 {@link Fixture}의 메서드로 바꾼다. */
	private static Fixture response() {
		Segments segments = fullSegments();
		List<GroupInterval> segmentIntervals = new ArrayList<>();
		for (SegmentPoint cell : segments.ageGroup()) {
			segmentIntervals.add("20대".equals(cell.group())
					? new GroupInterval(cell.group(), new BigDecimal("0.105"), new BigDecimal("0.348"))
					: new GroupInterval(cell.group(), null, null));
		}
		segmentIntervals.add(new GroupInterval("여", new BigDecimal("0.2"), new BigDecimal("0.3")));
		segmentIntervals.add(new GroupInterval("남", new BigDecimal("0.006"), new BigDecimal("0.167")));
		return new Fixture(
				new Range(LocalDate.of(2026, 10, 20), LocalDate.of(2026, 11, 2), "week", "Asia/Seoul"),
				new Core(130, 17, 100, 15, false), new BigDecimal("0.15"),
				List.of(new TrendPoint(OCT_19, 6, 40, 5, 32, 4, new BigDecimal("0.125"), false),
						new TrendPoint(OCT_26, 7, 0, 0, 0, 0, null, true)),
				segments, new Interval(new BigDecimal("0.093"), new BigDecimal("0.233")), null, null, null,
				List.of(new PeriodInterval(OCT_19, new BigDecimal("0.05"), new BigDecimal("0.281")),
						new PeriodInterval(OCT_26, null, null)),
				segmentIntervals, defaultRatios(segments), List.of(), null);
	}

	/** 응답 하나를 조금씩 바꿔 가며 쓰려는 테스트용 값 묶음. 바꾼 복사본을 돌려준다. */
	private record Fixture(Range range, Core core, BigDecimal conversionRate, List<TrendPoint> trend,
			Segments segments, Interval overallInterval, Impression impression, PricePosition pricePosition,
			CategoryBaseline categoryBaseline, List<PeriodInterval> trendIntervals,
			List<GroupInterval> segmentIntervals, List<SegmentRatio> segmentRatios, List<String> keyTargetGroups,
			KeyTargetGap keyTargetGap) {

		Fixture unit(String unit) {
			return new Fixture(new Range(this.range.from(), this.range.to(), unit, this.range.timezone()), this.core,
					this.conversionRate, this.trend, this.segments, this.overallInterval, this.impression,
					this.pricePosition, this.categoryBaseline, this.trendIntervals, this.segmentIntervals, this.segmentRatios, this.keyTargetGroups, this.keyTargetGap);
		}

		Fixture core(Core core) {
			return new Fixture(this.range, core, this.conversionRate, this.trend, this.segments, this.overallInterval,
					this.impression, this.pricePosition, this.categoryBaseline, this.trendIntervals, this.segmentIntervals,
					this.segmentRatios, this.keyTargetGroups, this.keyTargetGap);
		}

		Fixture conversionRate(String rate) {
			return new Fixture(this.range, this.core, (rate != null) ? new BigDecimal(rate) : null, this.trend,
					this.segments, this.overallInterval, this.impression, this.pricePosition, this.categoryBaseline, this.trendIntervals,
					this.segmentIntervals, this.segmentRatios, this.keyTargetGroups, this.keyTargetGap);
		}

		Fixture overallInterval(String lower, String upper) {
			Interval interval = (lower != null) ? new Interval(new BigDecimal(lower), new BigDecimal(upper)) : null;
			return new Fixture(this.range, this.core, this.conversionRate, this.trend, this.segments, interval,
					this.impression, this.pricePosition, this.categoryBaseline, this.trendIntervals, this.segmentIntervals,
					this.segmentRatios, this.keyTargetGroups, this.keyTargetGap);
		}

		Fixture impression(Impression impression) {
			return new Fixture(this.range, this.core, this.conversionRate, this.trend, this.segments,
					this.overallInterval, impression, this.pricePosition, this.categoryBaseline, this.trendIntervals, this.segmentIntervals,
					this.segmentRatios, this.keyTargetGroups, this.keyTargetGap);
		}

		Fixture pricePosition(PricePosition pricePosition) {
			return new Fixture(this.range, this.core, this.conversionRate, this.trend, this.segments,
					this.overallInterval, this.impression, pricePosition, this.categoryBaseline, this.trendIntervals, this.segmentIntervals,
					this.segmentRatios, this.keyTargetGroups, this.keyTargetGap);
		}

		Fixture categoryBaseline(CategoryBaseline categoryBaseline) {
			return new Fixture(this.range, this.core, this.conversionRate, this.trend, this.segments,
					this.overallInterval, this.impression, this.pricePosition, categoryBaseline, this.trendIntervals,
					this.segmentIntervals, this.segmentRatios, this.keyTargetGroups, this.keyTargetGap);
		}

		Fixture segments(Segments segments) {
			return new Fixture(this.range, this.core, this.conversionRate, this.trend, segments, this.overallInterval,
					this.impression, this.pricePosition, this.categoryBaseline, this.trendIntervals, List.of(), this.segmentRatios, this.keyTargetGroups, this.keyTargetGap);
		}

		Fixture keyTargetGroups(List<String> keyTargetGroups) {
			return new Fixture(this.range, this.core, this.conversionRate, this.trend, this.segments,
					this.overallInterval, this.impression, this.pricePosition, this.categoryBaseline, this.trendIntervals,
					this.segmentIntervals, this.segmentRatios, keyTargetGroups, this.keyTargetGap);
		}

		Fixture segmentRatios(List<SegmentRatio> segmentRatios) {
			return new Fixture(this.range, this.core, this.conversionRate, this.trend, this.segments,
					this.overallInterval, this.impression, this.pricePosition, this.categoryBaseline, this.trendIntervals,
					this.segmentIntervals, segmentRatios, this.keyTargetGroups, this.keyTargetGap);
		}

		Fixture keyTargetGap(KeyTargetGap keyTargetGap) {
			return new Fixture(this.range, this.core, this.conversionRate, this.trend, this.segments,
					this.overallInterval, this.impression, this.pricePosition, this.categoryBaseline, this.trendIntervals,
					this.segmentIntervals, this.segmentRatios, this.keyTargetGroups, keyTargetGap);
		}

		ProductMetricsResponse build() {
			Proposed proposed = new Proposed(this.overallInterval, new Previous(new BigDecimal("0.125"), 4, 32, null),
					this.impression, this.pricePosition, this.categoryBaseline,
					new Sample(new Judgement("judgeable", "positive", "판정 가능"), "표본 판정 가능", "판정 가능"),
					this.trendIntervals, this.segmentIntervals, this.segmentRatios, this.keyTargetGroups, this.keyTargetGap,
					JUDGEMENTS, PRICE_SURVEY);
			return new ProductMetricsResponse(UUID.randomUUID(), this.range,
					new CollectionInfo(Instant.parse("2026-10-26T01:00:00Z"), "로그인한 소비자의 상세 조회·가상 구매"), this.core,
					this.conversionRate, this.trend, this.segments, proposed);
		}

	}

}
