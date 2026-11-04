package com.naeilmarket.rocket.naver;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-195: 네이버 쇼핑인사이트 조회 기간. Asia/Seoul 오늘 기준 지난주 일요일에 끝나고 월요일에 시작하는 N주(8주 = 56일)다.
 */
class NaverPeriodTests {

	@ParameterizedTest(name = "{0} → {1} ~ {2}")
	@CsvSource({
			// 수요일(KST) → 지난주 일요일 11-01까지 8주
			"2026-11-04T03:00:00Z, 2026-09-07, 2026-11-01",
			// 일요일(KST): 이번 주가 끝나지 않았으므로 지난주 일요일(11-01)까지
			"2026-11-08T14:00:00Z, 2026-09-07, 2026-11-01",
			// 월요일 0시 직후(KST, UTC로는 일요일 15시): 방금 끝난 일요일(11-08)까지
			"2026-11-08T15:00:00Z, 2026-09-14, 2026-11-08",
			// 일요일 23:59(KST, UTC로는 일요일 14:59): 아직 일요일이므로 11-01까지
			"2026-11-08T14:59:59Z, 2026-09-07, 2026-11-01" })
	void lastEightWeeksEndOnLastSunday(Instant now, LocalDate start, LocalDate end) {
		NaverPeriod period = NaverPeriod.lastWeeks(Clock.fixed(now, ZoneOffset.UTC), 8);

		assertThat(period.startDate()).isEqualTo(start);
		assertThat(period.endDate()).isEqualTo(end);
		assertThat(ChronoUnit.DAYS.between(period.startDate(), period.endDate()) + 1).isEqualTo(56);
		assertThat(period.startDate().getDayOfWeek()).hasToString("MONDAY");
		assertThat(period.endDate().getDayOfWeek()).hasToString("SUNDAY");
	}

}
