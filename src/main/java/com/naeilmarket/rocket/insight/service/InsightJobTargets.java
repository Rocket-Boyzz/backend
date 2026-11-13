package com.naeilmarket.rocket.insight.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import com.naeilmarket.rocket.ai.job.store.AiJobProperties;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;
import com.naeilmarket.rocket.dashboard.service.KstDateRange;

/**
 * 인사이트 작업마다 완료 결과를 저장할 때 필요한 대상(상품·정규화한 기간)을 서버 메모리에 기억한다(ROC-203, 공통 ADR-053). 작업
 * 보관소({@link AiJobStore})는 종류와 상관없는 값만 두므로 여기에 둔다({@code IdeaAnalysisRecords}와 같은 방식).
 *
 * <p>
 * 기록은 접수 때만 만들고, 완료 결과를 저장했거나 작업이 실패·삭제되면 지운다. 그 밖(보관 기간 경과·상한 정리)은 새 기록을 넣을 때 보관소의 jobId
 * 목록을 한 번 받아 비교해 지운다. 서버를 재시작하면 보관소와 함께 사라진다(그 작업의 완료 결과는 저장되지 않는다).
 */
@Component
class InsightJobTargets {

	private final ConcurrentHashMap<String, Target> targets = new ConcurrentHashMap<>();

	private final AiJobStore store;

	private final AiJobProperties properties;

	private final Clock clock;

	InsightJobTargets(AiJobStore store, AiJobProperties properties, Clock clock) {
		this.store = store;
		this.properties = properties;
		this.clock = clock;
	}

	/** 접수한 작업의 대상을 기억한다. 그 전에 보관 기간이 지났거나 보관소에 없는 작업의 기록을 지운다. */
	void add(String jobId, UUID productId, KstDateRange period) {
		purge();
		this.targets.put(jobId, new Target(productId, period, this.clock.instant()));
	}

	Optional<Target> find(String jobId) {
		return Optional.ofNullable(this.targets.get(jobId));
	}

	void remove(String jobId) {
		this.targets.remove(jobId);
	}

	int size() {
		return this.targets.size();
	}

	/** 보관소의 jobId 목록을 한 번만 받아 비교한다. */
	private void purge() {
		Instant now = this.clock.instant();
		Set<String> stored = this.store.jobIds();
		this.targets.entrySet()
			.removeIf((entry) -> !stored.contains(entry.getKey())
					|| !now.isBefore(entry.getValue().addedAt().plus(this.properties.ttl())));
	}

	/**
	 * @param productId 대상 상품
	 * @param period 정규화한 요청 기간(AI에 보낸 from·to, 중복 방지 키와 같다)
	 * @param addedAt 기록한 시각
	 */
	record Target(UUID productId, KstDateRange period, Instant addedAt) {

	}

}
