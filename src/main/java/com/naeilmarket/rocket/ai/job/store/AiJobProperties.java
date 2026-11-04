package com.naeilmarket.rocket.ai.job.store;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * AI 작업(인사이트 등)의 서버 메모리 보관 설정({@code rocket.ai.jobs.*}, 공통 ADR-043 제안, docs/adr/2026-11-04-insight-jobs.md).
 * 두 값 모두 팀 합의 전 임시값이다.
 *
 * @param ttl 작업을 만든(접수한) 때부터 보관하는 시간. 이 시간이 지나면 작업 조회는 404 {@code JOB_NOT_FOUND}다. 0 이하면 기동하지 않는다
 * @param maxEntries 보관하는 작업의 최대 수. 넘으면 가장 오래된 끝난 작업부터 지운다. 1보다 작으면 기동하지 않는다
 */
@ConfigurationProperties(prefix = "rocket.ai.jobs")
public record AiJobProperties(@DefaultValue("24h") Duration ttl, @DefaultValue("2000") int maxEntries) {

	public AiJobProperties {
		if (ttl == null || ttl.isNegative() || ttl.isZero()) {
			throw new IllegalArgumentException("rocket.ai.jobs.ttl must be greater than zero");
		}
		if (maxEntries < 1) {
			throw new IllegalArgumentException("rocket.ai.jobs.max-entries must be at least 1");
		}
	}

}
