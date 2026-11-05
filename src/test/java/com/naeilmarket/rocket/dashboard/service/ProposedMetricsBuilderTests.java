package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.naeilmarket.rocket.consumer.entity.AgeGroup;
import com.naeilmarket.rocket.consumer.entity.Gender;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.GroupInterval;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Impression;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Judgement;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.JudgementCard;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.PeriodInterval;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.PricePosition;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Proposed;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Segments;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.TrendPoint;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.CoreCounts;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.SegmentCounts;

import static com.naeilmarket.rocket.dashboard.service.TrendJudgementTests.week;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-138 서버 판정 묶음 {@code proposed}(공통 ADR-029·040 제안, ADR 2026-11-03-dashboard-judgements). 값·순서·판정 카드 문장(임시
 * 문구)을 SQL 없이 본다. DB까지 거친 응답은 {@code ProductJudgementsApiTests}가 본다.
 */
class ProposedMetricsBuilderTests {

	private static final SmallSampleRule SMALL_SAMPLE = new SmallSampleRule(30);

	private static final LocalDate OCT_19 = LocalDate.of(2026, 10, 19);

	private static final LocalDate OCT_26 = LocalDate.of(2026, 10, 26);

	private static final LocalDate NOV_2 = LocalDate.of(2026, 11, 2);

	private static final LocalDate NOV_9 = LocalDate.of(2026, 11, 9);

	private final ProposedMetricsBuilder builder = new ProposedMetricsBuilder(SMALL_SAMPLE, 100,
			new BigDecimal("1.2"));

	/** 4주, 첫 주 120명 중 30명·마지막 주 150명 중 70명 전환. */
	private static final List<TrendPoint> FOUR_WEEKS = List.of(week(OCT_19, 4, 120, 30), week(OCT_26, 7, 80, 20),
			week(NOV_2, 7, 60, 20), week(NOV_9, 3, 150, 70));

	/** 전체 400명 중 150명 구매(0.375). 30대(·여) 100명 중 70명, 20대(·여) 300명 중 80명. */
	private static final CoreCounts CORE = new CoreCounts(500, 200, 400, 150, 800, 400);

	private static final Segments SEGMENTS = SegmentCells.fill(List.of(
			new SegmentCounts(AgeGroup.THIRTIES, null, 100, 70), new SegmentCounts(AgeGroup.TWENTIES, null, 300, 80),
			new SegmentCounts(null, Gender.FEMALE, 400, 150),
			new SegmentCounts(AgeGroup.THIRTIES, Gender.FEMALE, 100, 70),
			new SegmentCounts(AgeGroup.TWENTIES, Gender.FEMALE, 300, 80)), SMALL_SAMPLE);

	@Test
	@DisplayName("ROC-138: 데이터가 있으면 구간·표본·핵심 타깃·직전 칸·노출·판정 카드 3장을 모두 채운다")
	void fullProposed() {
		Proposed proposed = this.builder.build(CORE, CoreCounts.NONE, FOUR_WEEKS, FOUR_WEEKS, SEGMENTS, null);

		// 150/400
		assertThat(proposed.conversionInterval().lower().toString()).isEqualTo("0.329");
		assertThat(proposed.conversionInterval().upper().toString()).isEqualTo("0.423");
		assertThat(proposed.trendIntervals()).extracting(PeriodInterval::period)
			.containsExactly(OCT_19, OCT_26, NOV_2, NOV_9);
		assertThat(proposed.trendIntervals().get(0).lower().toString()).isEqualTo("0.181");
		assertThat(proposed.trendIntervals().get(0).upper().toString()).isEqualTo("0.334");
		assertThat(proposed.segmentIntervals()).extracting(GroupInterval::group)
			.containsExactly("10대", "20대", "30대", "40대", "50대+", "여", "남");
		assertThat(proposed.segmentIntervals().get(0).lower()).isNull();
		assertThat(proposed.segmentIntervals().get(0).upper()).isNull();
		assertThat(proposed.segmentIntervals().get(2).lower()).isNotNull();
		assertThat(proposed.keyTargetGroups()).containsExactly("30대", "30대·여");

		assertThat(proposed.sample().judgement()).isEqualTo(new Judgement("judgeable", "positive", "판정 가능"));
		assertThat(proposed.sample().label()).isEqualTo("표본 판정 가능 (100명 이상)");
		assertThat(proposed.sample().shortLabel()).isEqualTo("판정 가능");

		// 끝에서 두 번째 칸(11-02 주): 60명 중 20명
		assertThat(proposed.previous().conversionRate()).isEqualByComparingTo("0.333");
		assertThat(proposed.previous().uniqueBuyers()).isEqualTo(20);
		assertThat(proposed.previous().uniqueViewers()).isEqualTo(60);
		// 직전 칸의 노출 집계를 주지 않으면(고유 노출자 0명) 노출 대비 조회율은 없다
		assertThat(proposed.previous().viewRate()).isNull();

		assertThat(proposed.impression().uniqueImpressed()).isEqualTo(800);
		assertThat(proposed.impression().viewRate().toString()).isEqualTo("0.5");

		assertThat(proposed.judgements()).extracting(JudgementCard::key).containsExactly("sample", "trend", "target");
		assertThat(proposed.judgements()).extracting(JudgementCard::label)
			.containsExactly("표본 충분도", "기간 추이", "핵심 타깃");
		assertThat(proposed.judgements().get(0).judgement()).isEqualTo(proposed.sample().judgement());
		assertThat(proposed.judgements().get(0).basis())
			.isEqualTo("고른 기간의 고유 조회자 400명입니다. 30명 미만은 판정 보류, 30명 이상 100명 미만은 예비, 100명 이상은 판정 가능입니다.");
		assertThat(proposed.judgements().get(1).judgement()).isEqualTo(new Judgement("rising", "positive", "상승"));
		assertThat(proposed.judgements().get(1).basis()).isEqualTo(
				"첫 주(2026-10-19 주) 25.0%(18.1~33.4%)보다 마지막 주(2026-11-09 주) 46.7%(38.9~54.6%)의 전환율 95% 구간이 높습니다.");
		assertThat(proposed.judgements().get(2).judgement()).isEqualTo(new Judgement("candidates", "positive", "후보 2개"));
		assertThat(proposed.judgements().get(2).basis())
			.isEqualTo("30대, 30대·여: 조회자 30명 이상, 전체 전환율 대비 1.2배 이상, 95% 구간 하한이 전체 전환율(37.5%)보다 높습니다.");
	}

	@Test
	@DisplayName("ROC-138: 가격 위치는 받은 값을 그대로 싣고, 데이터 없음이어도 싣는다")
	void pricePositionPassesThrough() {
		PricePosition position = new PricePosition(new BigDecimal("0.118"), 1863, 1370, 1888, 2083, "g");

		assertThat(this.builder.build(CORE, CoreCounts.NONE, FOUR_WEEKS, FOUR_WEEKS, SEGMENTS, position)
			.pricePosition()).isSameAs(position);
		assertThat(this.builder
			.build(new CoreCounts(0, 0, 0, 0, 0, 0), CoreCounts.NONE, List.of(), List.of(), Segments.EMPTY, position)
			.pricePosition()).isSameAs(position);
		assertThat(this.builder.build(CORE, CoreCounts.NONE, FOUR_WEEKS, FOUR_WEEKS, SEGMENTS, null)
			.pricePosition()).isNull();
	}

	@Test
	@DisplayName("ROC-138: 데이터 없음이면 구간·직전 칸은 null, 배열은 비고, 세 판정은 모두 판정 보류다")
	void noData() {
		Proposed proposed = this.builder.build(new CoreCounts(0, 0, 0, 0, 0, 0), CoreCounts.NONE, List.of(), List.of(),
				Segments.EMPTY, null);

		assertThat(proposed.conversionInterval()).isNull();
		assertThat(proposed.previous()).isNull();
		assertThat(proposed.impression()).isNull();
		assertThat(proposed.trendIntervals()).isEmpty();
		assertThat(proposed.segmentIntervals()).isEmpty();
		assertThat(proposed.keyTargetGroups()).isEmpty();
		assertThat(proposed.sample().judgement()).isEqualTo(new Judgement("insufficient", "caution", "판정 보류"));
		assertThat(proposed.sample().label()).isEqualTo("표본 판정 보류 (30명 미만)");
		assertThat(proposed.judgements()).extracting((card) -> card.judgement().code())
			.containsExactly("insufficient", "insufficient", "insufficient");
		assertThat(proposed.judgements().get(1).basis()).isEqualTo("고른 기간에 수집된 조회·구매가 없어 판정하지 않습니다.");
		assertThat(proposed.judgements().get(2).basis())
			.isEqualTo("고른 기간의 고유 조회자가 30명 미만이라 고객군 결론을 내리지 않습니다.");
	}

	@Test
	@DisplayName("ROC-138: 기간 추이 판정 카드의 문장은 하락·변화 없음·판정 보류·비교 불가마다 다르다")
	void trendCardSentences() {
		assertThat(trendCard(List.of(week(OCT_19, 7, 150, 70), week(OCT_26, 7, 120, 30))))
			.isEqualTo(card("trend", "기간 추이", new Judgement("falling", "caution", "하락"),
					"첫 주(2026-10-19 주) 46.7%(38.9~54.6%)보다 마지막 주(2026-10-26 주) 25.0%(18.1~33.4%)의 전환율 95% 구간이 낮습니다."));
		assertThat(trendCard(List.of(week(OCT_19, 7, 120, 30), week(OCT_26, 7, 150, 40))))
			.isEqualTo(card("trend", "기간 추이", new Judgement("flat", "neutral", "변화 판정 없음"),
					"첫 주(2026-10-19 주) 25.0%(18.1~33.4%)와 마지막 주(2026-10-26 주) 26.7%(20.2~34.3%)의 전환율 95% 구간이 겹쳐 변화를 판정하지 않습니다."));
		assertThat(trendCard(List.of(week(OCT_19, 7, 29, 10), week(OCT_26, 7, 150, 40))))
			.isEqualTo(card("trend", "기간 추이", new Judgement("insufficient", "neutral", "판정 보류"),
					"첫 주 또는 마지막 주의 고유 조회자가 30명 미만이라 판정하지 않습니다."));
		assertThat(trendCard(List.of(week(OCT_19, 7, 120, 30))))
			.isEqualTo(card("trend", "기간 추이", new Judgement("not_comparable", "neutral", "비교 불가"),
					"고른 기간이 한 주 안이라 비교할 주가 없습니다."));
	}

	@Test
	@DisplayName("ROC-138: 핵심 타깃 조건을 채운 고객군이 없으면 후보 없음과 조건 문장이다")
	void noKeyTarget() {
		Segments even = SegmentCells.fill(List.of(new SegmentCounts(AgeGroup.TWENTIES, null, 400, 150),
				new SegmentCounts(null, Gender.FEMALE, 400, 150),
				new SegmentCounts(AgeGroup.TWENTIES, Gender.FEMALE, 400, 150)), SMALL_SAMPLE);

		Proposed proposed = this.builder.build(CORE, CoreCounts.NONE, FOUR_WEEKS, FOUR_WEEKS, even, null);

		assertThat(proposed.keyTargetGroups()).isEmpty();
		assertThat(proposed.judgements().get(2)).isEqualTo(card("target", "핵심 타깃",
				new Judgement("none", "neutral", "후보 없음"),
				"조회자 30명 이상, 전체 전환율 대비 1.2배 이상, 95% 구간 하한이 전체 전환율(37.5%)보다 높은 고객군이 없습니다."));
	}

	@Test
	@DisplayName("ROC-138: 상품 전체가 소표본이면 핵심 타깃은 판정 보류다(고른 기간 기준, ADR-039). 표본은 30~99명이면 예비다")
	void smallCoreAndPreliminarySample() {
		Proposed small = this.builder.build(new CoreCounts(20, 5, 20, 5, 0, 0), CoreCounts.NONE, List.of(), List.of(),
				SEGMENTS, null);
		Proposed preliminary = this.builder.build(new CoreCounts(45, 5, 45, 5, 0, 0), CoreCounts.NONE, List.of(),
				List.of(),
				Segments.EMPTY, null);

		assertThat(small.judgements().get(2).judgement())
			.isEqualTo(new Judgement("insufficient", "neutral", "판정 보류"));
		assertThat(small.keyTargetGroups()).isEmpty();
		assertThat(preliminary.sample().judgement()).isEqualTo(new Judgement("preliminary", "neutral", "예비"));
		assertThat(preliminary.sample().label()).isEqualTo("표본 예비 (30명 이상 100명 미만)");
		assertThat(preliminary.judgements().get(0).basis()).startsWith("고른 기간의 고유 조회자 45명입니다.");
	}

	@Test
	@DisplayName("ROC-138: 노출 대비 조회율 = 노출과 조회가 모두 있는 소비자 ÷ 고유 노출자(0~1, 소수 셋째 자리 HALF_UP, 끝 0 제거). 노출이 없으면 impression이 null이다")
	void impressionViewRate() {
		// 조회자가 노출자보다 많아도(노출 없이 조회만 한 소비자) 분자는 노출·조회 모두 있는 소비자라 1을 넘지 않는다
		Impression half = this.builder.build(new CoreCounts(150, 0, 150, 0, 100, 50), CoreCounts.NONE, List.of(),
				List.of(), Segments.EMPTY, null)
			.impression();
		assertThat(half.uniqueImpressed()).isEqualTo(100);
		assertThat(half.viewRate().toString()).isEqualTo("0.5");
		assertThat(this.builder.build(new CoreCounts(150, 0, 150, 0, 3, 1), CoreCounts.NONE, List.of(), List.of(),
				Segments.EMPTY, null)
			.impression()
			.viewRate()
			.toString()).isEqualTo("0.333");
		assertThat(this.builder.build(new CoreCounts(150, 0, 150, 0, 3, 3), CoreCounts.NONE, List.of(), List.of(),
				Segments.EMPTY, null)
			.impression()
			.viewRate()
			.toString()).isEqualTo("1");
		assertThat(this.builder.build(new CoreCounts(0, 0, 0, 0, 3, 0), CoreCounts.NONE, List.of(), List.of(),
				Segments.EMPTY, null)
			.impression()
			.viewRate()
			.toString()).isEqualTo("0");
		assertThat(this.builder.build(new CoreCounts(150, 0, 150, 0, 0, 0), CoreCounts.NONE, List.of(), List.of(),
				Segments.EMPTY, null)
			.impression()).isNull();
	}

	@Test
	@DisplayName("ROC-138: 직전 칸은 응답 trend의 끝에서 두 번째 칸이고 칸이 1개면 null이다. 조회자 0명 칸의 구간은 null이다")
	void previousAndEmptyCellInterval() {
		TrendPoint emptyDay = new TrendPoint(OCT_26, 1, 0, 0, 0, 0, null, true);
		TrendPoint day = week(OCT_26.plusDays(1), 1, 40, 10);

		Proposed two = this.builder.build(CORE, CoreCounts.NONE, List.of(emptyDay, day), FOUR_WEEKS, SEGMENTS, null);
		Proposed one = this.builder.build(CORE, CoreCounts.NONE, List.of(day), FOUR_WEEKS, SEGMENTS, null);

		assertThat(two.previous().uniqueViewers()).isZero();
		assertThat(two.previous().conversionRate()).isNull();
		assertThat(two.trendIntervals().get(0).lower()).isNull();
		assertThat(two.trendIntervals().get(0).upper()).isNull();
		assertThat(two.trendIntervals().get(1).lower()).isNotNull();
		assertThat(one.previous()).isNull();
		// 추이 판정은 주 칸(weekTrend)으로 한다
		assertThat(one.judgements().get(1).judgement().code()).isEqualTo("rising");
	}

	@Test
	@DisplayName("ROC-138: previous.viewRate는 직전 칸의 노출 집계로 impression.viewRate와 같은 식·반올림으로 만든다(분자 ÷ 고유 노출자, 0~1, 끝 0 제거)")
	void previousViewRateUsesSameFormulaAsImpression() {
		CoreCounts previousCells = new CoreCounts(30, 0, 30, 0, 3, 1);

		Proposed proposed = this.builder.build(CORE, previousCells, FOUR_WEEKS, FOUR_WEEKS, SEGMENTS, null);

		assertThat(proposed.previous().viewRate().toString()).isEqualTo("0.333");
		assertThat(proposed.impression().viewRate().toString()).isEqualTo("0.5");
		// 직전 칸의 다른 값은 trend 칸 그대로다
		assertThat(proposed.previous().uniqueViewers()).isEqualTo(60);
		assertThat(this.builder.build(CORE, new CoreCounts(0, 0, 0, 0, 8, 8), FOUR_WEEKS, FOUR_WEEKS, SEGMENTS, null)
			.previous()
			.viewRate()
			.toString()).isEqualTo("1");
		assertThat(this.builder.build(CORE, new CoreCounts(0, 0, 0, 0, 3, 0), FOUR_WEEKS, FOUR_WEEKS, SEGMENTS, null)
			.previous()
			.viewRate()
			.toString()).isEqualTo("0");
		assertThat(this.builder.build(CORE, new CoreCounts(5, 0, 5, 0, 0, 0), FOUR_WEEKS, FOUR_WEEKS, SEGMENTS, null)
			.previous()
			.viewRate()).isNull();
	}

	@Test
	@DisplayName("ROC-138: 직전 칸이 없으면(추이 칸 2개 미만) 직전 칸 노출 집계를 받아도 previous는 null이다")
	void previousStaysNullWithoutPreviousCell() {
		TrendPoint day = week(OCT_26, 1, 40, 10);

		Proposed proposed = this.builder.build(CORE, new CoreCounts(30, 0, 30, 0, 3, 1), List.of(day), FOUR_WEEKS,
				SEGMENTS, null);

		assertThat(proposed.previous()).isNull();
	}

	@Test
	@DisplayName("ROC-138: 문장의 기준 숫자는 설정값에서 만든다(소표본 10명, 판정 가능 50명, 1.5배)")
	void sentencesUseSettings() {
		ProposedMetricsBuilder custom = new ProposedMetricsBuilder(new SmallSampleRule(10), 50,
				new BigDecimal("1.5"));

		Proposed proposed = custom.build(new CoreCounts(45, 5, 45, 5, 0, 0), CoreCounts.NONE, List.of(), List.of(),
				Segments.EMPTY, null);

		assertThat(proposed.sample().label()).isEqualTo("표본 예비 (10명 이상 50명 미만)");
		assertThat(proposed.judgements().get(0).basis())
			.isEqualTo("고른 기간의 고유 조회자 45명입니다. 10명 미만은 판정 보류, 10명 이상 50명 미만은 예비, 50명 이상은 판정 가능입니다.");
		assertThat(proposed.judgements().get(2).basis())
			.isEqualTo("조회자 10명 이상, 전체 전환율 대비 1.5배 이상, 95% 구간 하한이 전체 전환율(11.1%)보다 높은 고객군이 없습니다.");
	}

	@Test
	@DisplayName("ROC-138: 판정 카드 basis에는 날 수(N일)나 연도 없는 날짜(MM-dd)처럼 지표에 없는 숫자를 쓰지 않는다(ai PR #67 6절)")
	void basisUsesOnlyMetricsAndSettingNumbers() {
		List<List<TrendPoint>> weekCases = List.of(FOUR_WEEKS, List.of(week(OCT_19, 4, 150, 70), week(OCT_26, 3, 120, 30)),
				List.of(week(OCT_19, 7, 120, 30), week(OCT_26, 1, 150, 40)), List.of(week(OCT_19, 7, 29, 10), week(OCT_26, 7, 150, 40)),
				List.of(week(OCT_19, 2, 120, 30)));
		for (List<TrendPoint> weeks : weekCases) {
			List<JudgementCard> cards = this.builder.build(CORE, CoreCounts.NONE, weeks, weeks, SEGMENTS, null)
				.judgements();
			for (JudgementCard card : cards) {
				assertThat(card.basis()).as(card.basis()).doesNotContainPattern("\\d+일").doesNotContainPattern("(?<![\\d-])\\d{2}-\\d{2}")
					.doesNotContain("~99").doesNotContain("~49");
			}
		}
		assertThat(this.builder.build(CORE, CoreCounts.NONE, FOUR_WEEKS, FOUR_WEEKS, SEGMENTS,
				null).judgements().get(1).basis())
			.contains("2026-10-19", "2026-11-09");
	}

	private JudgementCard trendCard(List<TrendPoint> weeks) {
		return this.builder.build(CORE, CoreCounts.NONE, weeks, weeks, SEGMENTS, null).judgements().get(1);
	}

	private static JudgementCard card(String key, String label, Judgement judgement, String basis) {
		return new JudgementCard(key, label, judgement, basis);
	}

}
