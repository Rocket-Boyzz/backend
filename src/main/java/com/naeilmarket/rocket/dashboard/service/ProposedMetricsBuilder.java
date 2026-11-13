package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.CategoryBaseline;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.GroupInterval;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Impression;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Interval;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Judgement;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.JudgementCard;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.KeyTargetGap;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.PeriodInterval;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Previous;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.PriceSurvey;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Proposed;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Sample;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.SegmentPoint;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.SegmentRatio;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Segments;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.TestProductsBaseline;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.TrendPoint;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.CoreCounts;

/**
 * 서버 판정 묶음 {@code proposed} 만들기(ROC-138, 공통 ADR-029·040 제안, ADR 2026-11-03-dashboard-judgements). SQL을 부르지 않고 이미 센
 * 값(core·trend·주 칸 trend·segments)으로만 계산한다. 서버만 판정한다(AI에 맡기지 않는다, CLAUDE.md).
 *
 * <ul>
 * <li>기준값: 소표본(판정 보류) = {@link SmallSampleRule}(30명), 판정 가능 = 설정 {@code rocket.dashboard.judgeable-viewers}(100명), 핵심
 * 타깃 배수 = 설정 {@code rocket.dashboard.key-target-lift}(1.2), 핵심 타깃 1·2위 근소 기준 = 설정
 * {@code rocket.dashboard.key-target-close-gap}(0.01 = 1%p). 모두 제안값이다.</li>
 * <li>고객군 비교값(ROC-212, 공통 ADR-058 제안): 세 축 17칸의 전체 대비 배수 {@code segmentRatios}, 핵심 타깃 후보의 전환율 순 정렬, 1·2위 차이
 * {@code keyTargetGap}은 {@link KeyTargetComparison}이 정한다. 대시보드 응답과 AI 입력이 같은 값을 쓴다.</li>
 * <li>표본 단계·핵심 타깃은 고른 기간(운영 기간과 겹친 부분)의 값으로 판정한다(ADR-039).</li>
 * <li>기간 추이 판정은 요청 {@code unit}과 관계없이 주 칸으로 한다. 주 칸은 부르는 쪽이 준다({@link ProductMetricsService}).</li>
 * <li>문구는 모두 {@link JudgementLabels}(임시)에서 만든다.</li>
 * <li>가격 평가 분포({@code priceSurvey}, ROC-317)는 {@link PriceSurveyRule}이 만든 값을 그대로 싣는다. 판정에는 쓰지 않는다(가격 카드는 가격 위치와 카테고리 판정으로만 정한다).</li>
 * </ul>
 */
@Component
public class ProposedMetricsBuilder {

	static final String SAMPLE_KEY = "sample";

	static final String TREND_KEY = "trend";

	static final String TARGET_KEY = "target";

	static final String CATEGORY_KEY = "category";

	static final String PRICE_KEY = "price";

	/** 핵심 타깃 판정 코드: 상품 전체가 소표본 / 후보 없음 / 후보 있음. */
	static final String TARGET_INSUFFICIENT = "insufficient";

	static final String TARGET_NONE = "none";

	static final String TARGET_CANDIDATES = "candidates";

	private final SmallSampleRule smallSample;

	private final SampleStageRule sampleStage;

	private final KeyTargetRule keyTarget;

	private final CategoryBaselineRule categoryBaselineRule;

	private final KeyTargetComparison keyTargetComparison;

	private final PriceCheckRule priceCheck;

	/**
	 * @param judgeableViewers 판정 가능 최소 고유 조회자. 소표본 기준보다 커야 한다({@link SampleStageRule})
	 * @param keyTargetLift 핵심 타깃 상대 반응 최소 배수. 1 이상이어야 한다({@link KeyTargetRule})
	 * @param keyTargetCloseGap 핵심 타깃 1·2위 근소 판정 기준 비율(0.01 = 1%p). 0 초과 1 이하여야 한다({@link KeyTargetComparison})
	 * @param priceCheckDiffRate 가격 먼저 점검의 가격 차이 기준 비율. 0 이상이어야 한다({@link PriceCheckRule})
	 */
	public ProposedMetricsBuilder(SmallSampleRule smallSample,
			@Value("${rocket.dashboard.judgeable-viewers}") int judgeableViewers,
			@Value("${rocket.dashboard.key-target-lift}") BigDecimal keyTargetLift,
			@Value("${rocket.dashboard.key-target-close-gap}") BigDecimal keyTargetCloseGap,
			@Value("${rocket.dashboard.price-check-diff-rate}") BigDecimal priceCheckDiffRate) {
		this.smallSample = smallSample;
		this.sampleStage = new SampleStageRule(smallSample, judgeableViewers);
		this.keyTarget = new KeyTargetRule(smallSample, keyTargetLift);
		this.keyTargetComparison = new KeyTargetComparison(keyTargetCloseGap);
		this.categoryBaselineRule = new CategoryBaselineRule(smallSample);
		this.priceCheck = new PriceCheckRule(priceCheckDiffRate);
	}

	/**
	 * @param counts 상품 전체 원값. 데이터 없음이면 {@link CoreCounts#hasEvents()}가 {@code false}다
	 * @param previousCounts 직전 칸({@code trend}의 끝에서 두 번째 칸)의 날짜 범위를 기간으로 센 원값. {@code previous.viewRate}에만 쓴다(고유 노출자·노출과
	 * 조회가 모두 있는 소비자). 직전 칸이 없으면({@code trend}가 2칸 미만) 세지 않으므로 {@link CoreCounts#NONE}이다
	 * @param comparison 같은 세부 카테고리 비교 상품의 합({@link ProductMetricsService}). 세부 카테고리가 아니거나 카테고리가 없거나 고른 기간이 운영 기간과
	 * 겹치지 않아 비교할 수 없으면 {@code null}
	 * @param trend 응답 {@code trend}(요청 {@code unit}). 데이터 없음이면 빈 배열
	 * @param weekTrend 같은 기간의 주 칸 추이(요청이 주 단위면 {@code trend}와 같다). 데이터 없음이면 빈 배열
	 * @param segments 응답 {@code segments}. 데이터 없음이면 {@link Segments#EMPTY}
	 * @param price 가격 위치와 그 정확한 분수({@link PricePositionCalculator}). 조회 기간과 관계없이 가격 위치를 그대로 싣는다. 낼 수 없으면 {@code null}
	 * @param priceSurvey 가격 평가 분포(ROC-317, {@link PriceSurveyRule}). 이미 만든 값을 그대로 싣고 판정 카드·표본 단계에는 쓰지 않는다
	 */
	public Proposed build(CoreCounts counts, CoreCounts previousCounts, CategoryComparison comparison,
			List<TrendPoint> trend, List<TrendPoint> weekTrend, Segments segments, PriceReading price,
			PriceSurvey priceSurvey) {
		Interval conversionInterval = interval(WilsonInterval.of(counts.uniqueBuyers(), counts.uniqueViewers()));
		SampleStage stage = this.sampleStage.stage(counts.uniqueViewers());
		Judgement sampleJudgement = judgement(stage.code(), stage.tone(), JudgementLabels.sampleLabel(stage));
		Sample sample = new Sample(sampleJudgement, JudgementLabels.sampleLongLabel(stage, this.sampleStage),
				sampleJudgement.label());
		List<SegmentPoint> keyTargets = keyTargets(counts, segments);
		List<String> keyTargetGroups = keyTargets.stream().map(SegmentPoint::group).toList();
		KeyTargetGap keyTargetGap = this.keyTargetComparison.gap(keyTargets);
		CategoryBaselineRule.Code categoryCode = categoryCode(counts, comparison);
		CategoryBaseline categoryBaseline = categoryBaseline(counts, comparison, categoryCode);

		List<JudgementCard> judgements = List.of(
				new JudgementCard(SAMPLE_KEY, JudgementLabels.SAMPLE_CARD, sampleJudgement,
						JudgementLabels.sampleBasis(counts.uniqueViewers(), this.sampleStage)),
				categoryCard(counts, comparison, categoryCode), trendCard(counts, weekTrend),
				targetCard(counts, keyTargetGroups, keyTargetGap), priceCard(categoryCode, price));

		return new Proposed(conversionInterval, previous(trend, previousCounts), impression(counts),
				(price != null) ? price.position() : null, categoryBaseline, sample, trendIntervals(trend),
				segmentIntervals(segments), segmentRatios(counts, segments), keyTargetGroups, keyTargetGap, judgements,
				priceSurvey);
	}

	/** 카테고리 대비 판정 코드. 카테고리 비교가 없으면 판정 보류다. */
	private CategoryBaselineRule.Code categoryCode(CoreCounts counts, CategoryComparison comparison) {
		if (comparison == null) {
			return CategoryBaselineRule.Code.INSUFFICIENT;
		}
		return this.categoryBaselineRule.judge(counts.uniqueViewers(), counts.uniqueBuyers(),
				comparison.existing().uniqueViewers(), comparison.existing().uniqueBuyers());
	}

	/**
	 * 카테고리 비교 값. 비교할 수 없으면(comparison null) {@code null}이다. 기존 평균의 조회자가 0명이어도 객체는 있고 값만 비어 있다.
	 * 두 평균의 95% 구간(ROC-205)은 평균과 같은 합(Σ상품별 고유 구매자, Σ상품별 고유 조회자)으로 이 상품 구간과 같은 윌슨 식을 쓴다. 보여 주기만
	 * 하고 판정에는 쓰지 않는다(ADR 2026-11-05-category-baseline-interval).
	 */
	private CategoryBaseline categoryBaseline(CoreCounts counts, CategoryComparison comparison,
			CategoryBaselineRule.Code code) {
		if (comparison == null) {
			return null;
		}
		CategoryComparison.Sums existing = comparison.existing();
		CategoryComparison.Sums tests = comparison.tests();
		TestProductsBaseline testProducts = (tests != null)
				? new TestProductsBaseline(ConversionRate.of(tests.uniqueBuyers(), tests.uniqueViewers()),
						interval(WilsonInterval.of(tests.uniqueBuyers(), tests.uniqueViewers())), tests.uniqueViewers(),
						this.smallSample.isSmallSample(tests.uniqueViewers()))
				: null;
		return new CategoryBaseline(comparison.categoryName(),
				ConversionRate.of(existing.uniqueBuyers(), existing.uniqueViewers()),
				interval(WilsonInterval.of(existing.uniqueBuyers(), existing.uniqueViewers())), existing.uniqueViewers(),
				this.smallSample.isSmallSample(existing.uniqueViewers()),
				CategoryBaselineRule.ratio(counts.uniqueBuyers(), counts.uniqueViewers(), existing.uniqueBuyers(),
						existing.uniqueViewers()),
				judgement(code.code(), code.tone(), JudgementLabels.categoryLabel(code)), testProducts);
	}

	/** 카테고리 대비 반응 카드. 문장의 값은 응답에 있는 값(이 상품·기존 평균 전환율, 구간)과 설정 기준값만 쓴다. */
	private JudgementCard categoryCard(CoreCounts counts, CategoryComparison comparison,
			CategoryBaselineRule.Code code) {
		Judgement judgement = judgement(code.code(), code.tone(), JudgementLabels.categoryLabel(code));
		if (code == CategoryBaselineRule.Code.INSUFFICIENT) {
			JudgementLabels.CategoryHold reason = (comparison == null) ? JudgementLabels.CategoryHold.NO_BASELINE
					: this.smallSample.isSmallSample(counts.uniqueViewers())
							? JudgementLabels.CategoryHold.PRODUCT_SMALL : JudgementLabels.CategoryHold.BASELINE_SMALL;
			return new JudgementCard(CATEGORY_KEY, JudgementLabels.CATEGORY_CARD, judgement,
					JudgementLabels.categoryHoldBasis(reason, this.smallSample.minViewers()));
		}
		// 판정이 있으면 이 상품 조회자가 소표본이 아니라 전환율·구간이 있고, 기존 조회자가 소표본이 아니라 기존 평균이 있다
		CategoryComparison.Sums existing = comparison.existing();
		return new JudgementCard(CATEGORY_KEY, JudgementLabels.CATEGORY_CARD, judgement,
				JudgementLabels.categoryBasis(code, ConversionRate.of(counts.uniqueBuyers(), counts.uniqueViewers()),
						WilsonInterval.of(counts.uniqueBuyers(), counts.uniqueViewers()),
						ConversionRate.of(existing.uniqueBuyers(), existing.uniqueViewers())));
	}

	/** 가격 검토 방향 카드. 가격 평가("비싸다" 응답 비율)는 쓰지 않는다. */
	private JudgementCard priceCard(CategoryBaselineRule.Code category, PriceReading price) {
		PriceCheckRule.Code code = this.priceCheck.check(category, price);
		return new JudgementCard(PRICE_KEY, JudgementLabels.PRICE_CARD,
				judgement(code.code(), code.tone(), JudgementLabels.priceLabel(code)),
				JudgementLabels.priceBasis(code, category, (price != null) ? price.position().diffRate() : null,
						this.priceCheck.minDiffRate()));
	}

	private JudgementCard trendCard(CoreCounts counts, List<TrendPoint> weekTrend) {
		if (!counts.hasEvents()) {
			TrendJudgement.Code code = TrendJudgement.Code.INSUFFICIENT;
			return new JudgementCard(TREND_KEY, JudgementLabels.TREND_CARD,
					judgement(code.code(), code.tone(), JudgementLabels.trendLabel(code)),
					JudgementLabels.trendNoDataBasis());
		}
		TrendJudgement.Result result = TrendJudgement.judge(weekTrend, this.smallSample);
		TrendJudgement.Code code = result.code();
		return new JudgementCard(TREND_KEY, JudgementLabels.TREND_CARD,
				judgement(code.code(), code.tone(), JudgementLabels.trendLabel(code)),
				JudgementLabels.trendBasis(result, this.smallSample.minViewers()));
	}

	private JudgementCard targetCard(CoreCounts counts, List<String> keyTargetGroups, KeyTargetGap keyTargetGap) {
		if (this.smallSample.isSmallSample(counts.uniqueViewers())) {
			return new JudgementCard(TARGET_KEY, JudgementLabels.TARGET_CARD,
					judgement(TARGET_INSUFFICIENT, JudgementTone.NEUTRAL, JudgementLabels.targetInsufficientLabel()),
					JudgementLabels.targetInsufficientBasis(this.smallSample.minViewers()));
		}
		// 소표본이 아니면 고유 조회자가 1명 이상이라 전체 전환율이 있다
		BigDecimal overallRate = ConversionRate.of(counts.uniqueBuyers(), counts.uniqueViewers());
		if (keyTargetGroups.isEmpty()) {
			return new JudgementCard(TARGET_KEY, JudgementLabels.TARGET_CARD,
					judgement(TARGET_NONE, JudgementTone.NEUTRAL, JudgementLabels.targetNoneLabel()),
					JudgementLabels.targetNoneBasis(this.keyTarget, overallRate));
		}
		return new JudgementCard(TARGET_KEY, JudgementLabels.TARGET_CARD,
				judgement(TARGET_CANDIDATES, JudgementTone.POSITIVE,
						JudgementLabels.targetCandidatesLabel(keyTargetGroups.size())),
				JudgementLabels.targetCandidatesBasis(keyTargetGroups, this.keyTarget, overallRate, keyTargetGap,
						this.keyTargetComparison.closeGap()));
	}

	/**
	 * 핵심 타깃 후보 칸을 보이는 전환율 높은 순으로 모은다. 같은 전환율은 연령대 → 성별 → 연령대×성별 순서(응답 segments 순서)를 지킨다
	 * ({@link KeyTargetComparison#rank}, ROC-212). 후보 판정은 반올림 전 값으로 한다({@link KeyTargetRule}). 상품 전체가 소표본이면 고객군 결론을 내리지
	 * 않으므로 비운다(ADR-039, 핵심 타깃 카드의 판정 보류와 맞춘다).
	 */
	private List<SegmentPoint> keyTargets(CoreCounts counts, Segments segments) {
		if (this.smallSample.isSmallSample(counts.uniqueViewers())) {
			return List.of();
		}
		List<SegmentPoint> candidates = new ArrayList<>();
		for (List<SegmentPoint> axis : List.of(segments.ageGroup(), segments.gender(), segments.ageGroupGender())) {
			for (SegmentPoint cell : axis) {
				if (this.keyTarget.isCandidate(cell.uniqueViewers(), cell.uniqueBuyers(), counts.uniqueViewers(),
						counts.uniqueBuyers())) {
					candidates.add(cell);
				}
			}
		}
		return KeyTargetComparison.rank(candidates);
	}

	/**
	 * 세 축 17칸(연령대 → 성별 → 연령대×성별, {@code segments} 칸 순서)의 전체 대비 배수(ROC-212). 값이 없는 칸도 {@code ratio null}로 남긴다. 고객군 칸이
	 * 없으면(데이터 없음) 빈 배열이다. 소표본 칸·소표본 상품도 값은 싣는다(판정만 보류한다).
	 */
	private static List<SegmentRatio> segmentRatios(CoreCounts counts, Segments segments) {
		List<SegmentRatio> ratios = new ArrayList<>();
		for (List<SegmentPoint> axis : List.of(segments.ageGroup(), segments.gender(), segments.ageGroupGender())) {
			for (SegmentPoint cell : axis) {
				ratios.add(new SegmentRatio(cell.group(), KeyTargetComparison.ratio(cell.uniqueBuyers(),
						cell.uniqueViewers(), counts.uniqueBuyers(), counts.uniqueViewers())));
			}
		}
		return List.copyOf(ratios);
	}

	/** 값은 {@code trend} 칸 그대로이고, {@code viewRate}만 그 칸 범위로 센 노출 집계({@code previousCounts})로 만든다. */
	private static Previous previous(List<TrendPoint> trend, CoreCounts previousCounts) {
		if (trend.size() < 2) {
			return null;
		}
		TrendPoint cell = trend.get(trend.size() - 2);
		return new Previous(cell.conversionRate(), cell.uniqueBuyers(), cell.uniqueViewers(), viewRate(previousCounts));
	}

	/** 고유 노출자가 0명이면 null이다(ROC-157 2.4절). 분자는 노출과 조회가 모두 있는 소비자라 비율은 0~1이다. */
	private static Impression impression(CoreCounts counts) {
		if (counts.uniqueImpressed() == 0) {
			return null;
		}
		return new Impression(counts.uniqueImpressed(), viewRate(counts));
	}

	/**
	 * 노출 대비 조회율 = 노출과 조회가 모두 있는 소비자 ÷ 고유 노출자. 기간 전체({@code impression})와 직전 칸({@code previous})이 같은 식을 쓴다.
	 * @return 고유 노출자가 0명이면 {@code null}
	 */
	private static BigDecimal viewRate(CoreCounts counts) {
		return ConversionRate.of(counts.impressedViewers(), counts.uniqueImpressed());
	}

	private static List<PeriodInterval> trendIntervals(List<TrendPoint> trend) {
		return trend.stream().map((cell) -> {
			WilsonInterval interval = WilsonInterval.of(cell.uniqueBuyers(), cell.uniqueViewers());
			return new PeriodInterval(cell.period(), lower(interval), upper(interval));
		}).toList();
	}

	/** 연령대 5칸 다음 성별 2칸. 연령대×성별은 넣지 않는다(frontend {@code segmentIntervals} 주석). */
	private static List<GroupInterval> segmentIntervals(Segments segments) {
		List<GroupInterval> intervals = new ArrayList<>();
		for (List<SegmentPoint> axis : List.of(segments.ageGroup(), segments.gender())) {
			for (SegmentPoint cell : axis) {
				WilsonInterval interval = WilsonInterval.of(cell.uniqueBuyers(), cell.uniqueViewers());
				intervals.add(new GroupInterval(cell.group(), lower(interval), upper(interval)));
			}
		}
		return List.copyOf(intervals);
	}

	private static Interval interval(WilsonInterval interval) {
		return (interval != null) ? new Interval(interval.roundedLower(), interval.roundedUpper()) : null;
	}

	private static BigDecimal lower(WilsonInterval interval) {
		return (interval != null) ? interval.roundedLower() : null;
	}

	private static BigDecimal upper(WilsonInterval interval) {
		return (interval != null) ? interval.roundedUpper() : null;
	}

	private static Judgement judgement(String code, JudgementTone tone, String label) {
		return new Judgement(code, tone.value(), label);
	}

}
