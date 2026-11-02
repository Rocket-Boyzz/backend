package com.naeilmarket.rocket.support;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 테스트가 "지금"을 정할 수 있는 시계. 평소에는 시스템 시계(UTC)이고, {@link #fixAt}으로 멈춘 뒤 {@link #reset}으로 되돌린다.
 *
 * <p>
 * 대시보드 지표의 운영 기간 끝(오늘, Asia/Seoul)이 테스트를 실행한 날에 따라 바뀌지 않게 하려고 쓴다. 테스트 컨텍스트 하나를 여러 테스트가
 * 함께 쓰므로, 시계를 멈춘 테스트는 끝날 때 반드시 {@link #reset}한다.
 */
public class MutableClock extends Clock {

	private static final Clock SYSTEM = Clock.systemUTC();

	private final AtomicReference<Clock> delegate = new AtomicReference<>(SYSTEM);

	/** 시계를 이 시각에 멈춘다. */
	public void fixAt(Instant instant) {
		this.delegate.set(Clock.fixed(instant, ZoneOffset.UTC));
	}

	/** 시스템 시계로 되돌린다. */
	public void reset() {
		this.delegate.set(SYSTEM);
	}

	@Override
	public ZoneId getZone() {
		return this.delegate.get().getZone();
	}

	/** 시간대만 바꾼 시계. 이후 {@link #fixAt}·{@link #reset}을 따라가지 않는다. */
	@Override
	public Clock withZone(ZoneId zone) {
		return this.delegate.get().withZone(zone);
	}

	@Override
	public Instant instant() {
		return this.delegate.get().instant();
	}

}
