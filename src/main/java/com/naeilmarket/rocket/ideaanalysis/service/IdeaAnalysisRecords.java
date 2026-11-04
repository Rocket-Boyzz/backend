package com.naeilmarket.rocket.ideaanalysis.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.stereotype.Component;

import com.naeilmarket.rocket.ai.job.store.AiJobProperties;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;

/**
 * 1차 분석 작업마다 backend가 따로 기억하는 값(서버 메모리, ROC-195, docs/adr/2026-11-04-idea-analysis.md): 결과에 다시 붙일 한 줄 소개,
 * 네이버 단계 상태, 만든 본문, 제출 시도 횟수와 다음 시도 시각. 작업 보관소({@link AiJobStore})는 종류와 상관없는 값만 두므로 여기에 둔다.
 *
 * <p>
 * 기록은 <b>접수 때만</b> 만든다. 조회는 있는 기록만 쓰고 없으면 네이버 단계를 시작하지 않는다(지운 기록을 되살려 단계를 다시 하지 않게).
 *
 * <p>
 * 정리: 끝난 작업의 기록은 결과에 한 줄 소개를 붙인 뒤 바로 지운다. AI가 작업을 모른다(404)며 보관소에서 지운 작업은 작업 조회가 알려 지운다
 * ({@code AiJobProgressHandler#onRemoved}). 그 밖(보관 기간 경과·상한 정리)은 새 기록을 넣을 때 보관소의 jobId 목록을 한 번 받아 비교해 지운다.
 * 서버를 재시작하면 보관소와 함께 사라진다.
 *
 * <p>
 * 한 줄 소개는 기업이 쓴 글이라 로그에 남기지 않는다.
 */
@Component
public class IdeaAnalysisRecords {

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

	void remove(String jobId) {
		this.records.remove(jobId);
	}

	/** 그 작업의 네이버 단계. 기록이 없으면 비어 있다. 운영 확인·테스트용이다. */
	public Optional<NaverStage> stage(String jobId) {
		return find(jobId).map(JobRecord::stage);
	}

	int size() {
		return this.records.size();
	}

	/** 보관소의 jobId 목록을 한 번만 받아 비교한다(기록마다 보관소를 부르지 않는다). */
	void purge() {
		Instant now = this.clock.instant();
		Set<String> stored = this.store.jobIds();
		this.records.entrySet()
			.removeIf((entry) -> !stored.contains(entry.getKey())
					|| !now.isBefore(entry.getValue().createdAt.plus(this.properties.ttl())));
	}

	/** 네이버 조회 → AI 제출 단계. */
	public enum NaverStage {

		/** 아직 시작하지 않았거나, 제출에 실패해 다음 시도({@code nextAttemptAt} 이후의 조회)를 기다림. */
		NOT_STARTED,
		/** 스레드풀에 맡겨 진행 중. */
		IN_PROGRESS,
		/** AI가 받았거나(202·409 JOB_NOT_WAITING), 다시 보내도 소용없음(409 JOB_EXPIRED·404). */
		SUBMITTED,
		/** 다시 시도하지 않는다(제출 실패 상한, 최소 본문도 400, 1차 결과로 본문을 만들 수 없음). AI 작업은 대기 시간이 지나 WAIT_EXPIRED로 끝난다. */
		GAVE_UP

	}

	/**
	 * 작업 하나의 기록. 단계는 원자적으로 바꿔 같은 작업의 동시 조회가 단계를 두 번 시작하지 않게 한다. 단계 밖의 값은 진행 중인 작업 하나만 바꾸고,
	 * 조회 스레드는 {@link #tryStart}에서 읽기만 한다.
	 */
	static final class JobRecord {

		private final String oneLiner;

		private final Instant createdAt;

		private final AtomicReference<NaverStage> stage = new AtomicReference<>(NaverStage.NOT_STARTED);

		/** 만든 본문. 다음 시도는 네이버를 다시 부르지 않고 이것을 보낸다. */
		private volatile NaverResults preparedBody;

		/** {@link #preparedBody}가 최소 본문인지. 최소 본문이 400이면 더 보낼 본문이 없다. */
		private volatile boolean minimalBody;

		/** AI 제출이 일시 오류로 실패한 횟수. */
		private volatile int failedAttempts;

		/** 이 시각 전의 조회는 단계를 시작하지 않는다. */
		private volatile Instant nextAttemptAt;

		JobRecord(String oneLiner, Instant createdAt) {
			this.oneLiner = oneLiner;
			this.createdAt = createdAt;
		}

		/** 기업이 쓴 한 줄 소개(앞뒤 공백 제거). */
		String oneLiner() {
			return this.oneLiner;
		}

		NaverStage stage() {
			return this.stage.get();
		}

		NaverResults preparedBody() {
			return this.preparedBody;
		}

		boolean isMinimalBody() {
			return this.minimalBody;
		}

		int failedAttempts() {
			return this.failedAttempts;
		}

		/**
		 * 다음 시도 시각이 지났고 {@code NOT_STARTED}일 때만 {@code IN_PROGRESS}로 바꾸고 {@code true}. 동시에 불려도 한 호출만 이긴다.
		 */
		boolean tryStart(Instant now) {
			Instant next = this.nextAttemptAt;
			if (next != null && now.isBefore(next)) {
				return false;
			}
			return this.stage.compareAndSet(NaverStage.NOT_STARTED, NaverStage.IN_PROGRESS);
		}

		/** 만든 본문을 남긴다. */
		void keepBody(NaverResults body, boolean minimal) {
			this.preparedBody = body;
			this.minimalBody = minimal;
		}

		/** 스레드풀이 거절했다. 시도 횟수를 늘리지 않고 다음 조회 때 바로 다시 한다. */
		void release() {
			this.stage.compareAndSet(NaverStage.IN_PROGRESS, NaverStage.NOT_STARTED);
		}

		/** 제출 실패 하나를 센다. @return 지금까지 실패한 횟수 */
		int countFailure() {
			this.failedAttempts++;
			return this.failedAttempts;
		}

		/** {@code at} 이후의 조회에서 다시 하도록 되돌린다. */
		void retryAt(Instant at) {
			this.nextAttemptAt = at;
			this.stage.set(NaverStage.NOT_STARTED);
		}

		void markSubmitted() {
			this.preparedBody = null;
			this.stage.set(NaverStage.SUBMITTED);
		}

		/** @return 이 호출이 처음 {@code GAVE_UP}으로 바꿨는지(오류 로그·알림을 한 번만 남기려고) */
		boolean giveUp() {
			this.preparedBody = null;
			return this.stage.getAndSet(NaverStage.GAVE_UP) != NaverStage.GAVE_UP;
		}

		// 한 줄 소개·검색어가 로그에 남지 않게 한다.
		@Override
		public String toString() {
			return "JobRecord[stage=" + this.stage.get() + ", failedAttempts=" + this.failedAttempts
					+ ", hasPreparedBody=" + (this.preparedBody != null) + "]";
		}

	}

}
