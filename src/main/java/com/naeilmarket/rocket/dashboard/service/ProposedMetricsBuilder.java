package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.GroupInterval;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Impression;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Interval;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Judgement;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.JudgementCard;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.PeriodInterval;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.PricePosition;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Previous;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Proposed;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Sample;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.SegmentPoint;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Segments;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.TrendPoint;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.CoreCounts;

/**
 * 서버 판정 묶음 {@code proposed} 만들기(ROC-138, 공통 ADR-029·040 제안, ADR 2026-11-03-dashboard-judgements). SQL을 부르지 않고 이미 센
 * 값(core·trend·주 칸 trend·segments)으로만 계산한다. 서버만 판정한다(AI에 맡기지 않는다, CLAUDE.md).
 *
 * <ul>
 * <li>기준값: 소표본(판정 보류) = {@link SmallSampleRule}(30명), 판정 가능 = 설정 {@code rocket.dashboard.judgeable-viewers}(100명), 핵심
 * 타깃 배수 = 설정 {@code rocket.dashboard.key-target-lift}(1.2). 모두 제안값이다.</li>
 * <li>표본 단계·핵심 타깃은 고른 기간(운영 기간과 겹친 부분)의 값으로 판정한다(ADR-039).</li>
 * <li>기간 추이 판정은 요청 {@code unit}과 관계없이 주 칸으로 한다. 주 칸은 부르는 쪽이 준다({@link ProductMetricsService}).</li>
 * <li>문구는 모두 {@link JudgementLabels}(임시)에서 만든다.</li>
 * </ul>
 */
@Component
public class ProposedMetricsBuilder {

	static final String SAMPLE_KEY = "sample";

	static final String TREND_KEY = "trend";

	static final String TARGET_KEY = "target";

	/** 핵심 타깃 판정 코드: 상품 전체가 소표본 / 후보 없음 / 후보 있음. */
	static final String TARGET_INSUFFICIENT = "insufficient";

	static final String TARGET_NONE = "none";

	static final String TARGET_CANDIDATES = "candidates";

	private final SmallSampleRule smallSample;

	private final SampleStageRule sampleStage;

	private final KeyTargetRule keyTarget;

	/**
	 * @param judgeableViewers 판정 가능 최소 고유 조회자. 소표본 기준보다 커야 한다({@link SampleStageRule})
	 * @param keyTargetLift 핵심 타깃 상대 반응 최소 배수. 1 이상이어야 한다({@link KeyTargetRule})
	 */
	public ProposedMetricsBuilder(SmallSampleRule smallSample,
			@Value("${rocket.dashboard.judgeable-viewers}") int judgeableViewers,
			@Value("${rocket.dashboard.key-target-lift}") BigDecimal keyTargetLift) {
		this.smallSample = smallSample;
		this.sampleStage = new SampleStageRule(smallSample, judgeableViewers);
		this.keyTarget = new KeyTargetRule(smallSample, keyTargetLift);
	}

	/**
	 * @param counts 상품 전체 원값. 데이터 없음이면 {@link CoreCounts#hasEvents()}가 {@code false}다
	 * @param previousCounts 직전 칸({@code trend}의 끝에서 두 번째 칸)의 날짜 범위를 기간으로 센 원값. {@code previous.viewRate}에만 쓴다(고유 노출자·노출과
	 * 조회가 모두 있는 소비자). 직전 칸이 없으면({@code trend}가 2칸 미만) 세지 않으므로 {@link CoreCounts#NONE}이다
	 * @param trend 응답 {@code trend}(요청 {@code unit}). 데이터 없음이면 빈 배열
	 * @param weekTrend 같은 기간의 주 칸 추이(요청이 주 단위면 {@code trend}와 같다). 데이터 없음이면 빈 배열
	 * @param segments 응답 {@code segments}. 데이터 없음이면 {@link Segments#EMPTY}
	 * @param pricePosition 가격 위치({@link PricePositionCalculator}). 조회 기간과 관계없이 그대로 싣는다. 낼 수 없으면 {@code null}
	 */
	public Proposed build(CoreCounts counts, CoreCounts previousCounts, List<TrendPoint> trend, List<TrendPoint> weekTrend, Segments segments,
			PricePosition pricePosition) {
		Interval conversionInterval = interval(WilsonInterval.of(counts.uniqueBuyers(), counts.uniqueViewers()));
		SampleStage stage = this.sampleStage.stage(counts.uniqueViewers());
		Judgement sampleJudgement = judgement(stage.code(), stage.tone(), JudgementLabels.sampleLabel(stage));
		Sample sample = new Sample(sampleJudgement, JudgementLabels.sampleLongLabel(stage, this.sampleStage),
				sampleJudgement.label());
		List<String> keyTargetGroups = keyTargetGroups(counts, segments);

		List<JudgementCard> judgements = List.of(
				new JudgementCard(SAMPLE_KEY, JudgementLabels.SAMPLE_CARD, sampleJudgement,
						JudgementLabels.sampleBasis(counts.uniqueViewers(), this.sampleStage)),
				trendCard(counts, weekTrend), targetCard(counts, keyTargetGroups));

		return new Proposed(conversionInterval, previous(trend, previousCounts), impression(counts), pricePosition, sample,
				trendIntervals(trend),
				segmentIntervals(segments), keyTargetGroups, judgements);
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

	private JudgementCard targetCard(CoreCounts counts, List<String> keyTargetGroups) {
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
				JudgementLabels.targetCandidatesBasis(keyTargetGroups, this.keyTarget, overallRate));
	}

	/**
	 * 연령대 → 성별 → 연령대×성별 순서로 후보 칸 이름을 모은다(응답 segments 순서). 상품 전체가 소표본이면 고객군 결론을 내지 않으므로 비운다
	 * (ADR-039, 핵심 타깃 카드의 판정 보류와 맞춘다).
	 */
	private List<String> keyTargetGroups(CoreCounts counts, Segments segments) {
		if (this.smallSample.isSmallSample(counts.uniqueViewers())) {
			return List.of();
		}
		List<String> groups = new ArrayList<>();
		for (List<SegmentPoint> axis : List.of(segments.ageGroup(), segments.gender(), segments.ageGroupGender())) {
			for (SegmentPoint cell : axis) {
				if (this.keyTarget.isCandidate(cell.uniqueViewers(), cell.uniqueBuyers(), counts.uniqueViewers(),
						counts.uniqueBuyers())) {
					groups.add(cell.group());
				}
			}
		}
		return List.copyOf(groups);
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
