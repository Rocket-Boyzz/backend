package com.naeilmarket.rocket.ideaanalysis.service;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 1차 아이디어 분석의 네이버 단계 스레드풀 설정({@code rocket.idea-analysis.*}, ROC-195). 작업 조회 요청이 네이버 호출(최대 십수 번, 한 번에 최대
 * 8초)을 기다리지 않도록 이 스레드풀에 맡긴다. 값은 제안값이다.
 *
 * @param workerThreads 동시에 진행하는 네이버 단계 수. 1보다 작으면 기동하지 않는다
 * @param workerQueueCapacity 기다릴 수 있는 네이버 단계 수. 넘으면 거절하고 다음 조회 때 다시 시도한다. 1보다 작으면 기동하지 않는다
 */
@ConfigurationProperties(prefix = "rocket.idea-analysis")
public record IdeaAnalysisProperties(@DefaultValue("2") int workerThreads, @DefaultValue("50") int workerQueueCapacity) {

	public IdeaAnalysisProperties {
		if (workerThreads < 1) {
			throw new IllegalStateException("rocket.idea-analysis.worker-threads must be at least 1");
		}
		if (workerQueueCapacity < 1) {
			throw new IllegalStateException("rocket.idea-analysis.worker-queue-capacity must be at least 1");
		}
	}

}
