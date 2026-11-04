package com.naeilmarket.rocket.aijob.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * AI 작업 메모리 저장소 설정({@code rocket.ai.job-*}, 공통 ADR-043, docs/adr/2026-11-04-intro-draft-and-ai-jobs.md). 두 값 모두
 * 팀 합의 전 제안값이다.
 *
 * @param jobTtl 작업을 보관하는 시간. 마지막 갱신 시각({@code updatedAt}) 기준이라 화면이 폴링하는 진행 중 작업은 지워지지 않는다
 * @param jobMaxEntries 동시에 보관하는 작업 수 상한. 만료를 지워도 가득 차 있으면 새 작업은 AI를 부르기 전에 429다
 */
@ConfigurationProperties(prefix = "rocket.ai")
public record AiJobProperties(@DefaultValue("1h") Duration jobTtl, @DefaultValue("10000") int jobMaxEntries) {

	public AiJobProperties {
		if (jobTtl == null || jobTtl.isZero() || jobTtl.isNegative()) {
			throw new IllegalStateException("rocket.ai.job-ttl must be a positive duration");
		}
		if (jobMaxEntries <= 0) {
			throw new IllegalStateException("rocket.ai.job-max-entries must be greater than 0");
		}
	}

}
