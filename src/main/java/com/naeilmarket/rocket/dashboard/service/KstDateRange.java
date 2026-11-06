package com.naeilmarket.rocket.dashboard.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import java.util.Optional;

/**
 * Asia/Seoul 날짜로 양 끝을 포함하는 기간(지표 정의 초안 ROC-157 3절, ADR-010·016).
 *
 * <p>
 * 날짜 D는 {@code occurredAt}이 D 00:00 KST 이상, D+1 00:00 KST 미만이다. 예: {@code 2026-11-01T14:59:59Z}는 11-01,
 * {@code 2026-11-01T15:00:00Z}는 11-02.
 */
public record KstDateRange(LocalDate from, LocalDate to) {

	public static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

	public KstDateRange {
		Objects.requireNonNull(from, "from");
		Objects.requireNonNull(to, "to");
		if (from.isAfter(to)) {
			throw new IllegalArgumentException("from은 to보다 늦을 수 없다: " + from + " > " + to);
		}
	}

	/** 그 시각의 Asia/Seoul 날짜. */
	public static LocalDate kstDate(Instant instant) {
		return LocalDate.ofInstant(instant, ZONE);
	}

	/** 그 시각의 Asia/Seoul 날짜 다음 날 00:00(KST). 인사이트를 다시 만들 수 있는 시각이다(ROC-221). */
	public static Instant nextKstMidnight(Instant instant) {
		return kstDate(instant).plusDays(1).atStartOfDay(ZONE).toInstant();
	}

	/**
	 * 운영 기간 = 진열 시각의 KST 날짜 ~ 끝(초안 3.1절, ADR 2026-11-02-product-hidden-at). 끝은 진열 중이면 오늘(KST), 내린 상품이면 내린
	 * 시각의 KST 날짜다. 내린 날은 오늘을 넘지 않는다({@code min(내린 날, 오늘)}). 내린 시각은 DB 시계, 오늘은 앱 시계라 DB 시계가 앞서면
	 * 자정 근처에 내린 날이 앱의 오늘보다 하루 뒤일 수 있기 때문이다.
	 * @param hiddenAt 내린 시각({@code product.hiddenAt}). 진열 중이면 {@code null}. 내렸는데 값이 없는 행(V6 CHECK로 생기지 않음)도
	 * {@code null}로 받아 끝을 오늘로 본다
	 * @param now 지금. 끝(오늘 또는 내린 날)이 시계 차이로 진열일보다 앞서면 진열일 하루로 본다
	 */
	public static KstDateRange operatingPeriod(Instant listedAt, Instant hiddenAt, Instant now) {
		LocalDate start = kstDate(listedAt);
		LocalDate today = kstDate(now);
		LocalDate end = today;
		if (hiddenAt != null && kstDate(hiddenAt).isBefore(today)) {
			end = kstDate(hiddenAt);
		}
		return new KstDateRange(start, end.isBefore(start) ? start : end);
	}

	/** 두 기간이 겹치는 부분. 겹치는 날이 없으면 빈 값. */
	public Optional<KstDateRange> intersect(KstDateRange other) {
		LocalDate start = this.from.isAfter(other.from) ? this.from : other.from;
		LocalDate end = this.to.isBefore(other.to) ? this.to : other.to;
		return start.isAfter(end) ? Optional.empty() : Optional.of(new KstDateRange(start, end));
	}

	/** {@code from} 00:00 KST. 이 시각 이상을 센다. */
	public Instant startInclusive() {
		return this.from.atStartOfDay(ZONE).toInstant();
	}

	/** {@code to} 다음 날 00:00 KST. 이 시각 미만을 센다. */
	public Instant endExclusive() {
		return this.to.plusDays(1).atStartOfDay(ZONE).toInstant();
	}

}
