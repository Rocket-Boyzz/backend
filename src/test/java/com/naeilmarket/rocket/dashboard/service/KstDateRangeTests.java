package com.naeilmarket.rocket.dashboard.service;

import java.time.Instant;
import java.time.LocalDate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * ROC-134 조회 기간: Asia/Seoul 날짜로 양 끝을 포함하고, 운영 기간(진열일 ~ 오늘, 내린 상품은 내린 날. ROC-178)과 겹치는 부분만 쓴다(지표
 * 정의 초안 3.1~3.3절).
 */
class KstDateRangeTests {

	private static final LocalDate NOV_1 = LocalDate.of(2026, 11, 1);

	private static final LocalDate NOV_2 = LocalDate.of(2026, 11, 2);

	@Test
	@DisplayName("ROC-134: 날짜 D는 D 00:00 KST 이상 D+1 00:00 KST 미만이다(11-01 = 10-31T15:00Z ~ 11-01T15:00Z)")
	void kstDayBoundaries() {
		KstDateRange nov1 = new KstDateRange(NOV_1, NOV_1);

		assertThat(nov1.startInclusive()).isEqualTo(Instant.parse("2026-10-31T15:00:00Z"));
		assertThat(nov1.endExclusive()).isEqualTo(Instant.parse("2026-11-01T15:00:00Z"));
	}

	@Test
	@DisplayName("ROC-134: 2026-11-01T14:59:59Z의 KST 날짜는 11-01, 15:00:00Z는 11-02다")
	void kstDateOfInstant() {
		assertThat(KstDateRange.kstDate(Instant.parse("2026-11-01T14:59:59Z"))).isEqualTo(NOV_1);
		assertThat(KstDateRange.kstDate(Instant.parse("2026-11-01T15:00:00Z"))).isEqualTo(NOV_2);
	}

	@Test
	@DisplayName("ROC-134: 진열 중 상품의 운영 기간은 진열 시각의 KST 날짜 ~ 오늘(KST)이다")
	void operatingPeriod() {
		KstDateRange period = KstDateRange.operatingPeriod(Instant.parse("2026-10-25T16:00:00Z"), null,
				Instant.parse("2026-11-08T14:59:59Z"));

		assertThat(period).isEqualTo(new KstDateRange(LocalDate.of(2026, 10, 26), LocalDate.of(2026, 11, 8)));
	}

	@Test
	@DisplayName("ROC-134: 시계 차이로 오늘이 진열일보다 앞이어도 운영 기간은 진열일 하루다")
	void operatingPeriodNeverInverted() {
		KstDateRange period = KstDateRange.operatingPeriod(Instant.parse("2026-11-01T15:00:00Z"), null,
				Instant.parse("2026-11-01T14:59:59Z"));

		assertThat(period).isEqualTo(new KstDateRange(NOV_2, NOV_2));
	}

	@Test
	@DisplayName("ROC-178: 내린 상품의 운영 기간 끝은 내린 시각(hiddenAt)의 KST 날짜다. 14:59:59Z는 그날, 15:00:00Z는 다음 날")
	void operatingPeriodEndsOnHiddenDay() {
		Instant listedAt = Instant.parse("2026-10-25T16:00:00Z");
		Instant now = Instant.parse("2026-11-08T03:00:00Z");

		assertThat(KstDateRange.operatingPeriod(listedAt, Instant.parse("2026-10-31T14:59:59Z"), now))
			.isEqualTo(new KstDateRange(LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 31)));
		assertThat(KstDateRange.operatingPeriod(listedAt, Instant.parse("2026-10-31T15:00:00Z"), now))
			.isEqualTo(new KstDateRange(LocalDate.of(2026, 10, 26), NOV_1));
	}

	@Test
	@DisplayName("ROC-178: 내린 날이 오늘(앱 시계)보다 뒤면 끝은 오늘이다. DB 시계가 앱 시계보다 앞서 자정 근처에 내린 경우")
	void hiddenDayNeverAfterToday() {
		Instant listedAt = Instant.parse("2026-10-25T16:00:00Z");

		// 앱 시계는 11-01 23:59:59 KST, DB 시계로 기록한 내린 시각은 11-02 00:00:01 KST
		assertThat(KstDateRange.operatingPeriod(listedAt, Instant.parse("2026-11-01T15:00:01Z"),
				Instant.parse("2026-11-01T14:59:59Z")))
			.isEqualTo(new KstDateRange(LocalDate.of(2026, 10, 26), NOV_1));
		// 내린 날과 오늘이 같으면 그 날이다
		assertThat(KstDateRange.operatingPeriod(listedAt, Instant.parse("2026-11-01T03:00:00Z"),
				Instant.parse("2026-11-01T14:00:00Z")))
			.isEqualTo(new KstDateRange(LocalDate.of(2026, 10, 26), NOV_1));
	}

	@Test
	@DisplayName("ROC-178: 진열한 날 바로 내렸으면 운영 기간은 진열일 하루다. 시계 차이로 내린 날이 진열일보다 앞이어도 같다")
	void hiddenOnListedDayIsOneDay() {
		Instant now = Instant.parse("2026-11-08T03:00:00Z");

		assertThat(KstDateRange.operatingPeriod(Instant.parse("2026-11-01T15:00:00Z"),
				Instant.parse("2026-11-02T14:00:00Z"), now))
			.isEqualTo(new KstDateRange(NOV_2, NOV_2));
		assertThat(KstDateRange.operatingPeriod(Instant.parse("2026-11-01T15:00:00Z"),
				Instant.parse("2026-11-01T14:59:59Z"), now))
			.isEqualTo(new KstDateRange(NOV_2, NOV_2));
	}

	@Test
	@DisplayName("ROC-134: 겹치는 부분만 남기고, 겹치는 날이 없으면 빈 값이다")
	void intersect() {
		KstDateRange operating = new KstDateRange(LocalDate.of(2026, 10, 26), LocalDate.of(2026, 11, 8));

		assertThat(operating.intersect(new KstDateRange(LocalDate.of(2026, 10, 20), LocalDate.of(2026, 11, 15))))
			.contains(operating);
		assertThat(operating.intersect(new KstDateRange(NOV_1, NOV_2))).contains(new KstDateRange(NOV_1, NOV_2));
		assertThat(operating.intersect(new KstDateRange(LocalDate.of(2026, 11, 8), LocalDate.of(2026, 11, 9))))
			.contains(new KstDateRange(LocalDate.of(2026, 11, 8), LocalDate.of(2026, 11, 8)));
		assertThat(operating.intersect(new KstDateRange(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 25))))
			.isEmpty();
		assertThat(operating.intersect(new KstDateRange(LocalDate.of(2026, 11, 9), LocalDate.of(2026, 11, 9))))
			.isEmpty();
	}

	@Test
	@DisplayName("ROC-134: 시작일이 종료일보다 늦은 기간은 만들 수 없다")
	void rejectsInvertedRange() {
		assertThatIllegalArgumentException().isThrownBy(() -> new KstDateRange(NOV_2, NOV_1));
	}

}
