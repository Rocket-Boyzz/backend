package com.naeilmarket.rocket.insight.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.stereotype.Component;

import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.CategoryBaseline;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.GroupInterval;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Impression;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Interval;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.KeyTargetGap;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.PeriodInterval;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.PricePosition;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Proposed;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.SegmentPoint;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.SegmentRatio;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Segments;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.TestProductsBaseline;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.TrendPoint;
import com.naeilmarket.rocket.dashboard.service.MetricsUnit;
import com.naeilmarket.rocket.dashboard.service.SmallSampleRule;
import com.naeilmarket.rocket.insight.dto.AiInsightInput;

import static com.naeilmarket.rocket.insight.service.InsightMetricNames.named;

/**
 * 대시보드 지표 응답({@link ProductMetricsResponse})을 AI 입력({@link AiInsightInput})으로 바꾼다(ROC-187, ai#67
 * {@code docs/api/insight-input.md}, ADR 2026-11-04-insight-input, 공통 ADR-030). SQL을 부르지 않고 이미 계산된 값만 옮긴다. 값을 새로
 * 계산하거나 고치지 않는다(전환율·소표본·구간·판정은 서버가 이미 계산했다).
 *
 * <ul>
 * <li>이름은 {@code {앞말} {지표}}({@link InsightMetricNames}). 어느 앞말에 어느 지표가 붙는지는 명세 4절 표를 따른다: 상품 전체·추이 칸은 조회 수·가상
 * 구매 수까지, 고객군(연령대·성별·연령대×성별)은 고유 수·전환율, 구간은 상품 전체·추이 칸·연령대·성별에만(교차 칸 제외).</li>
 * <li>비율(전환율·구간·노출 대비 조회율·가격 차이·기존 상품 평균 전환율·다른 테스트 상품 평균 전환율)은 대시보드 값 × 100이다. 배수({@code 기존 상품 대비 상대 반응(배)})는 × 100 하지 않고 그대로다. 이미 소수 셋째 자리로 반올림된 값이라 다시 반올림하지 않는다.
 * {@link BigDecimal#movePointRight}는 자리만 옮기고 소수 자릿수가 음수가 되지 않으므로 JSON에 지수 표기가 나가지 않는다. 개수·금액은 정수 그대로다.</li>
 * <li><b>값이 없는 지표는 키를 넣지 않는다</b>({@code null}도 {@code 0}도 아니다): 조회자 0명 칸·고객군의 전환율과 구간, 노출 없음의 노출 지표 2개, 가격 위치
 * 없음의 가격 지표 5개, 카테고리 비교 없음(기존 평균이 없거나 ratio가 없음)의 비교 지표 2개(ROC-199), 다른 기업 2곳 미만({@code testProducts}가 null)의 다른 테스트 상품 평균 2개(ROC-235). 조회자·구매자·조회 수·구매 수 0은 그대로 넣는다.</li>
 * <li>지표 순서는 정해져 있다(상품 전체 → 추이 칸 → 연령대 → 성별 → 연령대×성별). 같은 입력은 같은 순서다.</li>
 * <li>고객군 비교값(ROC-212, 공통 ADR-058 제안): 칸마다 {@code {앞말} 전체 대비 배수(배)}를 그 칸의 전환율·구간 바로 뒤에 넣고(대시보드
 * {@code proposed.segmentRatios} 값 그대로, × 100 하지 않는다), 1·2위 전환율 차이는 {@code 핵심 타깃 1·2위 전환율 차이(%p)}(대시보드 {@code diff} × 100)를
 * 마지막 고객군 지표 뒤에 넣는다. 판정 코드는 {@code input.keyTargetGap.code}다. 값이 없는 칸의 배수, 후보 2개 미만의 차이·코드는 키를 넣지 않는다.</li>
 * <li>{@code smallSampleGroups}는 {@code smallSample}인 고객군 칸의 이름(앞말 포함, 0명·교차 칸 포함)이고, {@code keyTargetGroups}는
 * {@code proposed.keyTargetGroups}(전환율 높은 순)에 칸이 속한 축의 앞말을 붙인 것이다. 순서를 다시 정하지 않는다. 어느 축과도 맞지 않는 이름은 짐작하지 않고
 * {@link IllegalStateException}으로 멈춘다(서버 계산과 이 변환이 어긋난 것이다).</li>
 * <li>{@code judgements}는 {@code proposed.judgements}를 그대로 넣는다(ROC-199부터 sample·category·trend·target·price 5장).</li>
 * <li>넣지 않는 것: 개인 단위 값, 기업 ID, 상품명, 기업 입력 문장, {@code previous}, {@code trend[].days}, 카테고리 이름, 평균의 95% 구간(공통 ADR-057 결정 5).</li>
 * </ul>
 * 추이 칸의 {@code 고유 가상 구매자 수}는 명세 이름 그대로 {@code trend[].uniqueBuyers}다. 핵심 지표의 고유 구매자와 뜻이 다르다(전환한 조회자,
 * {@link TrendPoint}).
 */
@Component
public class AiInsightInputMapper {

	private final SmallSampleRule smallSample;

	/**
	 * @param smallSample 소표본 기준. {@code smallSampleRule} 문장의 숫자를 만든다(설정값이라 코드에 두지 않는다)
	 */
	public AiInsightInputMapper(SmallSampleRule smallSample) {
		this.smallSample = smallSample;
	}

	/**
	 * @param dashboard {@code unit=week}로 계산한 대시보드 지표 응답
	 * @throws IllegalStateException 주 단위 응답이 아니거나, 핵심 타깃 후보 이름이 고객군 칸 하나와 맞지 않을 때
	 */
	public AiInsightInput build(ProductMetricsResponse dashboard) {
		ProductMetricsResponse.Range range = dashboard.range();
		if (!MetricsUnit.WEEK.value().equals(range.unit())) {
			throw new IllegalStateException("인사이트 입력은 주 단위 지표로만 만든다: unit=" + range.unit());
		}
		Proposed proposed = dashboard.proposed();
		Segments segments = dashboard.segments();

		Map<String, BigDecimal> metrics = new LinkedHashMap<>();
		addOverall(metrics, dashboard, proposed);
		addTrend(metrics, dashboard.trend(), proposed.trendIntervals());
		addSegments(metrics, segments, proposed.segmentIntervals(), proposed.segmentRatios());
		AiInsightInput.KeyTargetGap keyTargetGap = addKeyTargetGap(metrics, proposed.keyTargetGap());

		return new AiInsightInput(
				new AiInsightInput.Range(range.from().toString(), range.to().toString(), InsightMetricNames.WEEK_LABEL,
						range.timezone()),
				dashboard.collection().basis(), "고유 조회자 " + this.smallSample.minViewers() + "명 미만",
				dashboard.core().smallSample(), metrics, smallSampleGroups(segments),
				keyTargetGroups(segments, proposed.keyTargetGroups()), keyTargetGap, proposed.judgements());
	}

	private static void addOverall(Map<String, BigDecimal> metrics, ProductMetricsResponse dashboard,
			Proposed proposed) {
		ProductMetricsResponse.Core core = dashboard.core();
		metrics.put(InsightMetricNames.VIEWS, count(core.views()));
		metrics.put(InsightMetricNames.PURCHASES, count(core.purchases()));
		metrics.put(InsightMetricNames.UNIQUE_VIEWERS, count(core.uniqueViewers()));
		metrics.put(InsightMetricNames.UNIQUE_BUYERS, count(core.uniqueBuyers()));
		putPercent(metrics, InsightMetricNames.CONVERSION_RATE, dashboard.conversionRate());
		Interval interval = proposed.conversionInterval();
		if (interval != null) {
			putPercent(metrics, InsightMetricNames.CONVERSION_LOWER, interval.lower());
			putPercent(metrics, InsightMetricNames.CONVERSION_UPPER, interval.upper());
		}
		Impression impression = proposed.impression();
		if (impression != null) {
			metrics.put(InsightMetricNames.UNIQUE_IMPRESSED, count(impression.uniqueImpressed()));
			putPercent(metrics, InsightMetricNames.IMPRESSION_VIEW_RATE, impression.viewRate());
		}
		PricePosition price = proposed.pricePosition();
		if (price != null) {
			String unit = price.amountUnit();
			metrics.put(InsightMetricNames.unitPrice(unit), count(price.unitPrice()));
			metrics.put(InsightMetricNames.categoryMedianPrice(unit), count(price.medianPrice()));
			metrics.put(InsightMetricNames.categoryP25Price(unit), count(price.p25Price()));
			metrics.put(InsightMetricNames.categoryP75Price(unit), count(price.p75Price()));
			putPercent(metrics, InsightMetricNames.PRICE_DIFF_RATE, price.diffRate());
		}
		CategoryBaseline baseline = proposed.categoryBaseline();
		if (baseline != null) {
			putPercent(metrics, InsightMetricNames.CATEGORY_BASELINE_RATE, baseline.conversionRate());
			// 배수는 대시보드 값(소수 둘째 자리) 그대로다. 퍼센트가 아니라 × 100 하지 않는다
			if (baseline.ratio() != null) {
				metrics.put(InsightMetricNames.CATEGORY_RELATIVE_RESPONSE, baseline.ratio());
			}
			// ROC-235(공통 ADR-060): 다른 기업 테스트 상품 평균. testProducts가 null(다른 기업 2곳 미만)이면 두 키 모두 넣지 않는다.
			// 조회자 수는 개수라 0이어도 넣고, 전환율은 조회자 합이 0이면 null이라 putPercent가 키를 뺀다. 구간·소표본 여부는 싣지 않는다
			TestProductsBaseline testProducts = baseline.testProducts();
			if (testProducts != null) {
				putPercent(metrics, InsightMetricNames.TEST_PRODUCTS_RATE, testProducts.conversionRate());
				metrics.put(InsightMetricNames.TEST_PRODUCTS_VIEWERS, count(testProducts.uniqueViewers()));
			}
		}
	}

	private static void addTrend(Map<String, BigDecimal> metrics, List<TrendPoint> trend,
			List<PeriodInterval> intervals) {
		Map<LocalDate, PeriodInterval> byPeriod = new HashMap<>();
		for (PeriodInterval interval : intervals) {
			byPeriod.put(interval.period(), interval);
		}
		for (TrendPoint cell : trend) {
			String prefix = InsightMetricNames.trendPrefix(cell.period().toString());
			metrics.put(named(prefix, InsightMetricNames.VIEWS), count(cell.views()));
			metrics.put(named(prefix, InsightMetricNames.PURCHASES), count(cell.purchases()));
			metrics.put(named(prefix, InsightMetricNames.UNIQUE_VIEWERS), count(cell.uniqueViewers()));
			metrics.put(named(prefix, InsightMetricNames.UNIQUE_BUYERS), count(cell.uniqueBuyers()));
			putPercent(metrics, named(prefix, InsightMetricNames.CONVERSION_RATE), cell.conversionRate());
			PeriodInterval interval = byPeriod.get(cell.period());
			if (interval != null) {
				putPercent(metrics, named(prefix, InsightMetricNames.CONVERSION_LOWER), interval.lower());
				putPercent(metrics, named(prefix, InsightMetricNames.CONVERSION_UPPER), interval.upper());
			}
		}
	}

	private static void addSegments(Map<String, BigDecimal> metrics, Segments segments, List<GroupInterval> intervals,
			List<SegmentRatio> ratios) {
		Map<String, GroupInterval> byGroup = new HashMap<>();
		for (GroupInterval interval : intervals) {
			byGroup.put(interval.group(), interval);
		}
		// 칸 이름은 세 축에서 겹치지 않아 이름으로 짝짓는다(keyTargetGroups와 같다)
		Map<String, BigDecimal> ratioByGroup = new HashMap<>();
		for (SegmentRatio ratio : ratios) {
			if (ratio.ratio() != null) {
				ratioByGroup.put(ratio.group(), ratio.ratio());
			}
		}
		addAxis(metrics, InsightMetricNames.AGE_GROUP_PREFIX, segments.ageGroup(), byGroup, ratioByGroup);
		addAxis(metrics, InsightMetricNames.GENDER_PREFIX, segments.gender(), byGroup, ratioByGroup);
		// 연령대×성별 칸은 구간을 싣지 않는다(명세 4절, 대시보드 segmentIntervals에도 없다). 배수는 싣는다.
		addAxis(metrics, InsightMetricNames.AGE_GROUP_GENDER_PREFIX, segments.ageGroupGender(), Map.of(),
				ratioByGroup);
	}

	private static void addAxis(Map<String, BigDecimal> metrics, String axisPrefix, List<SegmentPoint> cells,
			Map<String, GroupInterval> intervals, Map<String, BigDecimal> ratios) {
		for (SegmentPoint cell : cells) {
			String prefix = axisPrefix + " " + cell.group();
			metrics.put(named(prefix, InsightMetricNames.UNIQUE_VIEWERS), count(cell.uniqueViewers()));
			metrics.put(named(prefix, InsightMetricNames.UNIQUE_BUYERS), count(cell.uniqueBuyers()));
			putPercent(metrics, named(prefix, InsightMetricNames.CONVERSION_RATE), cell.rate());
			GroupInterval interval = intervals.get(cell.group());
			if (interval != null) {
				putPercent(metrics, named(prefix, InsightMetricNames.CONVERSION_LOWER), interval.lower());
				putPercent(metrics, named(prefix, InsightMetricNames.CONVERSION_UPPER), interval.upper());
			}
			// 배수는 대시보드 값(소수 둘째 자리) 그대로다. 퍼센트가 아니라 × 100 하지 않는다. 값이 없으면 키를 넣지 않는다
			BigDecimal ratio = ratios.get(cell.group());
			if (ratio != null) {
				metrics.put(named(prefix, InsightMetricNames.SEGMENT_RELATIVE_TO_OVERALL), ratio);
			}
		}
	}

	/**
	 * 핵심 타깃 1·2위 전환율 차이를 퍼센트포인트(대시보드 {@code diff} × 100, 다시 반올림하지 않는다)로 {@code metrics}에 넣고, 판정 코드를 돌려준다.
	 * @return 후보가 2개 미만이면(대시보드 {@code keyTargetGap}이 null) 아무것도 넣지 않고 {@code null}
	 */
	private static AiInsightInput.KeyTargetGap addKeyTargetGap(Map<String, BigDecimal> metrics, KeyTargetGap gap) {
		if (gap == null) {
			return null;
		}
		putPercent(metrics, InsightMetricNames.KEY_TARGET_GAP, gap.diff());
		return new AiInsightInput.KeyTargetGap(gap.code());
	}

	/** 소표본 칸의 이름(앞말 포함). 연령대 → 성별 → 연령대×성별 순서다. 조회자 0명 칸도 소표본이라 들어간다. */
	private static List<String> smallSampleGroups(Segments segments) {
		List<String> groups = new ArrayList<>();
		addSmallSample(groups, InsightMetricNames.AGE_GROUP_PREFIX, segments.ageGroup());
		addSmallSample(groups, InsightMetricNames.GENDER_PREFIX, segments.gender());
		addSmallSample(groups, InsightMetricNames.AGE_GROUP_GENDER_PREFIX, segments.ageGroupGender());
		return List.copyOf(groups);
	}

	private static void addSmallSample(List<String> groups, String axisPrefix, List<SegmentPoint> cells) {
		for (SegmentPoint cell : cells) {
			if (cell.smallSample()) {
				groups.add(axisPrefix + " " + cell.group());
			}
		}
	}

	/**
	 * 핵심 타깃 후보 이름에 그 칸이 속한 축의 앞말을 붙인다. 이름은 세 축에서 겹치지 않는다(연령대 {@code 30대}, 성별 {@code 여}, 교차
	 * {@code 30대·여}). 어느 축에서도 찾지 못하거나 둘 이상에서 찾으면 어느 쪽인지 짐작하지 않는다.
	 */
	private static List<String> keyTargetGroups(Segments segments, List<String> names) {
		List<String> groups = new ArrayList<>();
		for (String name : names) {
			List<String> matches = new ArrayList<>();
			collect(matches, InsightMetricNames.AGE_GROUP_PREFIX, segments.ageGroup(), name);
			collect(matches, InsightMetricNames.GENDER_PREFIX, segments.gender(), name);
			collect(matches, InsightMetricNames.AGE_GROUP_GENDER_PREFIX, segments.ageGroupGender(), name);
			if (matches.size() != 1) {
				throw new IllegalStateException(
						"핵심 타깃 후보 이름이 고객군 칸 하나와 맞지 않는다: name=" + name + " matches=" + matches.size());
			}
			groups.add(matches.get(0));
		}
		return List.copyOf(groups);
	}

	private static void collect(List<String> matches, String axisPrefix, List<SegmentPoint> cells, String name) {
		if (cells.stream().anyMatch((cell) -> Objects.equals(cell.group(), name))) {
			matches.add(axisPrefix + " " + name);
		}
	}

	private static BigDecimal count(long value) {
		return BigDecimal.valueOf(value);
	}

	/** 값이 없으면(null) 키를 넣지 않는다. 있으면 × 100이다(다시 반올림하지 않는다). */
	private static void putPercent(Map<String, BigDecimal> metrics, String name, BigDecimal ratio) {
		if (ratio != null) {
			metrics.put(name, ratio.movePointRight(2));
		}
	}

}
