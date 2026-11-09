package com.naeilmarket.rocket.insight.service;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Component;

import com.naeilmarket.rocket.ai.client.AiJob;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.job.service.AiJobProgressHandler;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;
import com.naeilmarket.rocket.dashboard.service.KstDateRange;
import com.naeilmarket.rocket.insight.persistence.AiInsight;
import com.naeilmarket.rocket.insight.persistence.AiInsightRepository;
import com.naeilmarket.rocket.insight.service.InsightJobTargets.Target;

/**
 * 인사이트 작업의 완료 결과를 DB에 저장하고, 메모리에 없는 작업을 DB에서 찾는다(ROC-203, 공통 ADR-053,
 * docs/adr/2026-11-05-insight-result-reuse.md).
 *
 * <ul>
 * <li><b>저장 시점</b>: 작업 조회·같은 키 재접수의 갱신({@code AiJobService#refresh})으로 작업이 {@code COMPLETED}가 된 것을 본 뒤 한 번
 * 저장한다. 접수 때 기억한 대상({@link InsightJobTargets})이 없으면(서버 재시작 등) 저장하지 않는다. 같은 작업을 동시에 갱신해도 저장소가
 * {@code on conflict do nothing}이라 행은 하나다.</li>
 * <li>접수일({@code requestedDate})은 완료 시각이 아니라 접수 시각({@link StoredAiJob#createdAt()})의 KST 날짜다. AI 입력(집계)이 접수
 * 때 계산되기 때문이다.</li>
 * <li>{@code FAILED} 작업은 저장하지 않는다. AI에 보낸 입력은 저장하지 않는다.</li>
 * <li>저장이 실패하면 예외를 던지고, {@code AiJobService}가 ERROR 로그를 남긴 뒤 조회 응답은 그대로 준다(결과는 메모리에서 계속 조회된다). 끝난
 * 작업은 조회 때 다시 갱신하지 않으므로, 다시 저장하는 곳은 같은 키 재접수다({@code InsightService}가 메모리의 오늘 완료 작업을 쓸 때
 * {@link #save}). 재접수 없이 메모리에서 사라지면(보관 기간·재시작) 그 결과는 저장되지 않는다.</li>
 * </ul>
 */
@Component
class InsightResultHandler implements AiJobProgressHandler {

	private static final Logger logger = LoggerFactory.getLogger(InsightResultHandler.class);

	private final InsightJobTargets targets;

	private final AiInsightRepository results;

	private final Clock clock;

	InsightResultHandler(InsightJobTargets targets, AiInsightRepository results, Clock clock) {
		this.targets = targets;
		this.results = results;
		this.clock = clock;
	}

	@Override
	public String type() {
		return InsightService.TYPE;
	}

	@Override
	public void afterStore(StoredAiJob updated, AiJob ai, String requestId) {
		if (updated.status() == AiJobStatus.FAILED) {
			this.targets.remove(updated.jobId());
			return;
		}
		if (updated.status() != AiJobStatus.COMPLETED) {
			return;
		}
		Optional<Target> target = this.targets.find(updated.jobId());
		if (target.isEmpty()) {
			// 동시 조회가 먼저 저장했거나, 접수한 뒤 서버가 재시작됐다.
			return;
		}
		if (updated.result() == null) {
			logger.warn("AI completed the insight job without a result; not stored: jobId={} requestId={}",
					updated.jobId(), requestId);
			this.targets.remove(updated.jobId());
			return;
		}
		save(updated, target.get().productId(), target.get().period());
	}

	/**
	 * 완료 작업의 결과를 저장한다. 이미 같은 jobId나 같은 날 같은 키의 행이 있으면 아무것도 하지 않는다. 저장하면 접수 기록을 지운다. 같은 키 재접수가
	 * 메모리의 완료 작업을 다시 쓸 때도 불러, 조회 때 저장이 실패했거나 아직 저장되기 전이어도 행을 남긴다.
	 * @param job {@code COMPLETED}이고 {@code result}가 있는 작업
	 * @param productId 대상 상품
	 * @param period 정규화한 요청 기간
	 * @throws org.springframework.dao.DataAccessException 저장 실패
	 */
	void save(StoredAiJob job, UUID productId, KstDateRange period) {
		this.results.insertIfAbsent(new AiInsight(job.companyId(), productId, period.from(), period.to(), job.jobId(),
				job.traceId(), job.result(), job.createdAt(), KstDateRange.kstDate(job.createdAt()),
				(job.completedAt() != null) ? job.completedAt() : this.clock.instant()));
		this.targets.remove(job.jobId());
	}

	@Override
	public void onRemoved(String jobId) {
		this.targets.remove(jobId);
	}

	@Override
	public Optional<StoredAiJob> findArchived(String jobId) {
		return this.results.findByJobId(jobId).map(InsightResultHandler::toJob);
	}

	/** 저장된 결과 행의 ID(ROC-230). 작업 조회 응답의 {@code insightId}다. */
	@Override
	public Optional<UUID> archivedId(StoredAiJob job) {
		return this.results.findIdByJobId(job.jobId());
	}

	/** 저장된 결과를 작업 조회 응답에 쓰는 완료 작업으로 바꾼다. 접수 시각이 {@code createdAt}이다. */
	static StoredAiJob toJob(AiInsight insight) {
		return new StoredAiJob(insight.jobId(), InsightService.TYPE, insight.companyId(), AiJobStatus.COMPLETED,
				insight.traceId(), null, insight.requestedAt(), insight.result(), null, insight.completedAt());
	}

}
