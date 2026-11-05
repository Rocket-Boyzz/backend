package com.naeilmarket.rocket.dashboard.service;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.TrendPoint;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.TrendCounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * ROC-135 추이 칸 만들기: 조회 범위 R 안의 모든 날(주)을 날짜 오름차순으로 내보내고, SQL이 돌려주지 않은 칸은 0으로 채운다(지표 정의 초안
 * 3.3·3.4·5.3절). 주는 월요일 시작이고 {@code days}는 그 칸에서 센 R 안의 날 수다.
 */
class TrendCellsTests {

	private static final LocalDate OCT_26 = LocalDate.of(2026, 10, 26);

	private static final LocalDate NOV_2 = LocalDate.of(2026, 11, 2);

	/** 소표본 기준 기본값 30명(ROC-137). 칸의 소표본 판정은 {@link SmallSampleRuleTests}와 API 테스트가 본다. */
	private static final SmallSampleRule SMALL_SAMPLE = new SmallSampleRule(30);

	@Test
	@DisplayName("ROC-135: 주의 시작은 그 주 월요일이다(일요일 11-01 → 10-26, 월요일 11-02 → 11-02), 일 단위는 그 날짜다")
	void periodStart() {
		assertThat(MetricsUnit.WEEK.periodStart(LocalDate.of(2026, 11, 1))).isEqualTo(OCT_26);
		assertThat(MetricsUnit.WEEK.periodStart(NOV_2)).isEqualTo(NOV_2);
		assertThat(MetricsUnit.WEEK.periodStart(LocalDate.of(2026, 11, 8))).isEqualTo(NOV_2);
		assertThat(MetricsUnit.DAY.periodStart(LocalDate.of(2026, 11, 1))).isEqualTo(LocalDate.of(2026, 11, 1));
	}

	@Test
	@DisplayName("ROC-135: 일 단위는 R의 모든 날을 days 1로 내보내고, 빈 날은 0 값·conversionRate null이다")
	void dailyCellsFillEmptyDays() {
		KstDateRange range = new KstDateRange(LocalDate.of(2026, 10, 30), LocalDate.of(2026, 11, 2));

		List<TrendPoint> cells = TrendCells.fill(range, MetricsUnit.DAY,
				List.of(new TrendCounts(LocalDate.of(2026, 10, 31), 3, 1, 2, 1)), SMALL_SAMPLE);

		assertThat(cells).containsExactly(empty(LocalDate.of(2026, 10, 30), 1),
				new TrendPoint(LocalDate.of(2026, 10, 31), 1, 3, 1, 2, 1, ConversionRate.of(1, 2), true),
				empty(LocalDate.of(2026, 11, 1), 1), empty(NOV_2, 1));
		assertThat(cells.get(0).conversionRate()).isNull();
	}

	@Test
	@DisplayName("ROC-135: 주 단위에서 R이 주 중간에 시작·끝나면 period는 그 주 월요일이고 days는 R 안의 날 수다(10-29~11-03 → 10-26 4일, 11-02 2일)")
	void weeklyCellsCountDaysInsideRange() {
		KstDateRange range = new KstDateRange(LocalDate.of(2026, 10, 29), LocalDate.of(2026, 11, 3));

		List<TrendPoint> cells = TrendCells.fill(range, MetricsUnit.WEEK, List.of(), SMALL_SAMPLE);

		assertThat(cells).containsExactly(empty(OCT_26, 4), empty(NOV_2, 2));
	}

	@Test
	@DisplayName("ROC-135: 주 단위에서 R이 월요일~일요일을 모두 덮으면 days는 7이다")
	void weeklyCellsFullWeeks() {
		KstDateRange range = new KstDateRange(OCT_26, LocalDate.of(2026, 11, 8));

		List<TrendPoint> cells = TrendCells.fill(range, MetricsUnit.WEEK,
				List.of(new TrendCounts(NOV_2, 5, 3, 3, 2), new TrendCounts(OCT_26, 4, 1, 4, 3)), SMALL_SAMPLE);

		assertThat(cells).containsExactly(new TrendPoint(OCT_26, 7, 4, 1, 4, 3, ConversionRate.of(3, 4), true),
				new TrendPoint(NOV_2, 7, 5, 3, 3, 2, ConversionRate.of(2, 3), true));
	}

	@Test
	@DisplayName("ROC-135: 하루짜리 R의 주 단위 칸은 days 1이다")
	void weeklyCellOfSingleDay() {
		KstDateRange range = new KstDateRange(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 1));

		assertThat(TrendCells.fill(range, MetricsUnit.WEEK, List.of(), SMALL_SAMPLE)).containsExactly(empty(OCT_26, 1));
	}

	@Test
	@DisplayName("ROC-135: SQL이 R의 칸이 아닌 period를 주면 숨기지 않고 실패한다(날짜 경계가 서로 다르다는 뜻)")
	void unknownPeriodFails() {
		KstDateRange range = new KstDateRange(OCT_26, LocalDate.of(2026, 11, 1));

		assertThatIllegalStateException().isThrownBy(() -> TrendCells.fill(range, MetricsUnit.WEEK,
				List.of(new TrendCounts(LocalDate.of(2026, 10, 27), 1, 0, 1, 0)), SMALL_SAMPLE));
	}

	@Test
	@DisplayName("ROC-138: 칸의 실제 범위는 칸 이름~칸 끝을 고른 기간 R로 자른 것이다(일 단위 하루, 주 단위 월~일, R 시작·끝에 잘린 주)")
	void cellRangeIsClippedByRange() {
		KstDateRange range = new KstDateRange(LocalDate.of(2026, 10, 29), LocalDate.of(2026, 11, 3));

		assertThat(TrendCells.cellRange(range, MetricsUnit.DAY, LocalDate.of(2026, 10, 31)))
			.isEqualTo(new KstDateRange(LocalDate.of(2026, 10, 31), LocalDate.of(2026, 10, 31)));
		// 10-26 주는 R 시작(10-29)에 잘리고, 11-02 주는 R 끝(11-03)에 잘린다
		assertThat(TrendCells.cellRange(range, MetricsUnit.WEEK, OCT_26))
			.isEqualTo(new KstDateRange(LocalDate.of(2026, 10, 29), LocalDate.of(2026, 11, 1)));
		assertThat(TrendCells.cellRange(range, MetricsUnit.WEEK, NOV_2))
			.isEqualTo(new KstDateRange(NOV_2, LocalDate.of(2026, 11, 3)));
		assertThat(TrendCells.cellRange(new KstDateRange(OCT_26, LocalDate.of(2026, 11, 8)), MetricsUnit.WEEK, NOV_2))
			.isEqualTo(new KstDateRange(NOV_2, LocalDate.of(2026, 11, 8)));
	}

	private static TrendPoint empty(LocalDate period, int days) {
		return new TrendPoint(period, days, 0, 0, 0, 0, null, true);
	}

}
