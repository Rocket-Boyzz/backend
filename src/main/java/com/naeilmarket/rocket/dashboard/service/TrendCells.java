package com.naeilmarket.rocket.dashboard.service;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.TrendPoint;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.TrendCounts;

/**
 * 추이 칸 만들기(지표 정의 초안 3.3·3.4·5.3절). 값은 SQL이 칸별로 센 것({@link TrendCounts})을 그대로 쓰고, 여기서는 조회 범위 R 안의 모든 칸을
 * 날짜 오름차순으로 늘어놓아 SQL이 돌려주지 않은 칸(이벤트가 없는 날·주)을 0으로 채운다.
 *
 * <ul>
 * <li>{@code period}: 일 단위는 그 날짜, 주 단위는 그 주 월요일. R이 주 중간에 시작해도 월요일이다(진열일 이전 날짜일 수 있다).</li>
 * <li>{@code days}: 칸에서 센 R 안의 날 수. 일 단위 1, 주 단위 1~7.</li>
 * <li>0 칸의 {@code conversionRate}는 {@code null}이다(고유 조회자 0, {@link ConversionRate}).</li>
 * <li>{@code smallSample}: 칸의 {@code uniqueViewers}로 {@link SmallSampleRule}이 판단한다(ROC-137). 0 칸은 {@code true}다.</li>
 * </ul>
 * 데이터 없음이면 칸을 만들지 않는 규칙(빈 배열)은 부르는 쪽({@link ProductMetricsService})이 정한다.
 */
final class TrendCells {

	private TrendCells() {
	}

	/**
	 * @param counts SQL이 센 칸. {@code period}는 R의 칸 이름 중 하나여야 한다
	 * @param smallSample 칸마다 적용할 소표본 판정
	 * @throws IllegalStateException R의 칸이 아닌 {@code period}가 있으면(SQL과 이 클래스의 날짜·주 경계가 다르다는 뜻이라 숨기지 않는다)
	 */
	static List<TrendPoint> fill(KstDateRange range, MetricsUnit unit, List<TrendCounts> counts,
			SmallSampleRule smallSample) {
		Map<LocalDate, TrendCounts> byPeriod = new HashMap<>();
		for (TrendCounts count : counts) {
			byPeriod.put(count.period(), count);
		}
		List<TrendPoint> cells = new ArrayList<>();
		for (LocalDate period = unit.periodStart(range.from()); !period.isAfter(range.to()); period = unit
			.nextPeriodStart(period)) {
			TrendCounts count = byPeriod.remove(period);
			KstDateRange cell = cellRange(range, unit, period);
			int days = (int) ChronoUnit.DAYS.between(cell.from(), cell.to()) + 1;
			cells.add((count != null) ? point(period, days, count, smallSample)
					: new TrendPoint(period, days, 0, 0, 0, 0, null, smallSample.isSmallSample(0)));
		}
		if (!byPeriod.isEmpty()) {
			throw new IllegalStateException("조회 범위 " + range + "의 " + unit.value() + " 칸이 아닌 집계: " + byPeriod.keySet());
		}
		return cells;
	}

	/**
	 * 칸 {@code period}에서 센 날짜 범위. 칸 이름({@code period})부터 칸 끝까지에서 고른 기간 R 밖을 자른 것이다. R이 주 중간에 시작·끝나면 첫 주·마지막 주는
	 * 7일보다 짧다. 칸에 속한 이벤트만 센 값(직전 칸 노출 집계 등)을 SQL로 다시 셀 때 이 범위를 쓴다.
	 * @param period R의 칸 이름 중 하나({@link MetricsUnit#periodStart})
	 */
	static KstDateRange cellRange(KstDateRange range, MetricsUnit unit, LocalDate period) {
		LocalDate from = period.isBefore(range.from()) ? range.from() : period;
		LocalDate lastDay = unit.nextPeriodStart(period).minusDays(1);
		return new KstDateRange(from, lastDay.isAfter(range.to()) ? range.to() : lastDay);
	}

	private static TrendPoint point(LocalDate period, int days, TrendCounts count, SmallSampleRule smallSample) {
		return new TrendPoint(period, days, count.views(), count.purchases(), count.uniqueViewers(),
				count.convertedViewers(), ConversionRate.of(count.convertedViewers(), count.uniqueViewers()),
				smallSample.isSmallSample(count.uniqueViewers()));
	}

}
