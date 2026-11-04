package com.naeilmarket.rocket.ideaanalysis.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.stereotype.Component;

import com.naeilmarket.rocket.ai.job.store.AiJobProperties;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;

/**
 * 1차 분석 작업마다 backend가 따로 기억하는 값(서버 메모리, ROC-195, docs/adr/2026-11-04-idea-analysis.md): 결과에 다시 붙일 한 줄 소개,
 * 네이버 단계 상태, 제출에 실패해 다시 보낼 본문. 작업 보관소({@link AiJobStore})는 종류와 상관없는 값만 두므로 여기에 둔다.
 *
 * <p>
 * 정리 규칙은 보관소와 같다: 접수 시각부터 보관 기간({@code rocket.ai.jobs.ttl})이 지났거나 보관소에서 사라진(상한 정리·AI 404·만료) 작업의 기록은
 * 새 기록을 넣을 때 모아 지운다. 끝난 작업의 기록은 결과에 한 줄 소개를 붙인 뒤 바로 지운다. 서버를 재시작하면 보관소와 함께 사라진다.
 *
 * <p>
 * 한 줄 소개는 기업이 쓴 글이라 로그에 남기지 않는다.
 */
@Component
class IdeaAnalysisRecords {

	private final ConcurrentHashMap<String, JobRecord> records = new ConcurrentHashMap<>();

	private final AiJobStore store;

	private final AiJobProperties properties;

	private final Clock clock;

	IdeaAnalysisRecords(AiJobStore store, AiJobProperties properties, Clock clock) {
		this.store = store;
		this.properties = properties;
		this.clock = clock;
	}

	/** 접수한 작업의 기록을 만든다. 그 전에 보관 기간이 지났거나 보관소에 없는 작업의 기록을 지운다. */
	void add(String jobId, String oneLiner) {
		purge();
		this.records.put(jobId, new JobRecord(oneLiner, this.clock.instant()));
	}

	Optional<JobRecord> find(String jobId) {
		return Optional.ofNullable(this.records.get(jobId));
	}

	/**
	 * 그 작업의 기록. 없으면(접수 기록이 사라진 경우) 한 줄 소개 없이 만든다. 네이버 단계는 한 줄 소개 없이도 할 수 있다.
	 */
	JobRecord findOrCreate(String jobId) {
		return this.records.computeIfAbsent(jobId, (ignored) -> new JobRecord(null, this.clock.instant()));
	}

	void remove(String jobId) {
		this.records.remove(jobId);
	}

	int size() {
		return this.records.size();
	}

	private void purge() {
		Instant now = this.clock.instant();
		this.records.entrySet()
			.removeIf((entry) -> !now.isBefore(entry.getValue().createdAt.plus(this.properties.ttl()))
					|| this.store.find(entry.getKey()).isEmpty());
	}

	/** 네이버 조회 → AI 제출 단계. */
	enum NaverStage {

		/** 아직 시작하지 않았거나, 제출에 실패해 다음 조회 때 다시 할 차례. */
		NOT_STARTED,
		/** 스레드풀에 맡겨 진행 중. */
		IN_PROGRESS,
		/** AI가 받았거나(202·409 JOB_NOT_WAITING), 다시 보내도 소용없음(409 JOB_EXPIRED·404). */
		SUBMITTED

	}

	/** 작업 하나의 기록. 단계는 원자적으로 바꿔 같은 작업의 동시 조회가 단계를 두 번 시작하지 않게 한다. */
	static final class JobRecord {

		private final String oneLiner;

		private final Instant createdAt;

		private final AtomicReference<NaverStage> stage = new AtomicReference<>(NaverStage.NOT_STARTED);

		/** 만든 뒤 제출하지 못한 네이버 본문. 다음 시도는 네이버를 다시 부르지 않고 이것을 보낸다. */
		private volatile NaverResults preparedBody;

		JobRecord(String oneLiner, Instant createdAt) {
			this.oneLiner = oneLiner;
			this.createdAt = createdAt;
		}

		/** 기업이 쓴 한 줄 소개(앞뒤 공백 제거). 모르면 {@code null}. */
		String oneLiner() {
			return this.oneLiner;
		}

		NaverStage stage() {
			return this.stage.get();
		}

		NaverResults preparedBody() {
			return this.preparedBody;
		}

		/** {@code NOT_STARTED}일 때만 {@code IN_PROGRESS}로 바꾸고 {@code true}. 동시에 불려도 한 호출만 이긴다. */
		boolean tryStart() {
			return this.stage.compareAndSet(NaverStage.NOT_STARTED, NaverStage.IN_PROGRESS);
		}

		/** 다음 조회 때 다시 하도록 되돌린다. 본문이 있으면 남겨 네이버를 다시 부르지 않게 한다. */
		void retryLater(NaverResults body) {
			if (body != null) {
				this.preparedBody = body;
			}
			this.stage.set(NaverStage.NOT_STARTED);
		}

		void markSubmitted() {
			this.preparedBody = null;
			this.stage.set(NaverStage.SUBMITTED);
		}

		// 한 줄 소개·검색어가 로그에 남지 않게 한다.
		@Override
		public String toString() {
			return "JobRecord[stage=" + this.stage.get() + ", hasPreparedBody=" + (this.preparedBody != null) + "]";
		}

	}

}
