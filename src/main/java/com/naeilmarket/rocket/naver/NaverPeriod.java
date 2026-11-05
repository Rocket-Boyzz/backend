package com.naeilmarket.rocket.naver;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;

/**
 * 네이버 쇼핑인사이트 조회 기간(주 단위). 주는 월요일에 시작한다(api-convention). 끝나지 않은 이번 주는 값이 덜 쌓여 추이를 왜곡하므로 넣지
 * 않고, Asia/Seoul 오늘 기준 <b>지난주 일요일</b>에 끝나는 {@code weeks}주를 조회한다(8주면 56일, 시작일은 월요일).
 *
 * @param startDate 시작일(월요일, 포함)
 * @param endDate 종료일(일요일, 포함)
 */
public record NaverPeriod(LocalDate startDate, LocalDate endDate) {

	/** 쇼핑인사이트·AI 트렌드 해석 모두 주 단위만 쓴다(ai#72 {@code Period.timeUnit}). */
	public static final String TIME_UNIT = "week";

	static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

	/**
	 * @param weeks 1 이상
	 */
	public static NaverPeriod lastWeeks(Clock clock, int weeks) {
		if (weeks < 1) {
			throw new IllegalArgumentException("weeks must be at least 1");
		}
		LocalDate today = LocalDate.ofInstant(clock.instant(), SEOUL);
		LocalDate end = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusDays(1);
		LocalDate start = end.minusDays(weeks * 7L - 1);
		return new NaverPeriod(start, end);
	}

}
