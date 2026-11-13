package com.naeilmarket.rocket.ai.job.store;

import java.time.Clock;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import com.naeilmarket.rocket.ai.client.AiJob;
import com.naeilmarket.rocket.ai.client.AiJobError;
import com.naeilmarket.rocket.ai.client.AiJobStatus;

/**
 * AI 작업의 상태·결과를 backend 서버 메모리에 보관 기간(TTL)을 두고 임시로 보관한다(공통 ADR-043 제안: Redis 없음, ADR-007: AI 결과를 DB에
 * 저장하지 않음, docs/adr/2026-11-04-insight-jobs.md). 예외로 인사이트 완료 결과만 DB에도 저장한다(ROC-203, 공통 ADR-053, 이 클래스 밖
 * {@code InsightResultHandler}).
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>메모리 값은 서버를 재시작하면 사라지고, 서버가 둘 이상이면 서버마다 따로다. 없는 작업은 호출하는 쪽이 404 {@code JOB_NOT_FOUND}로 바꾼다.</li>
 * <li>보관 기간은 접수 시각({@link StoredAiJob#createdAt()}) 기준이다. {@code now >= createdAt + ttl}이면 없는 것으로 본다. 지운 것은 다음
 * 호출 때 모아서 지우므로(스케줄러 없음) 만료된 작업은 어떤 메서드로도 보이지 않는다.</li>
 * <li>상한({@code max-entries})을 넘으면 가장 오래된 <b>끝난</b> 작업부터 지운다. 진행 중 작업은 지우지 않는다. 진행 중 작업만으로 꽉
 * 찼는지는 {@link #hasRoom()}으로 AI를 부르기 전에 확인한다. 확인과 {@link #add} 사이에 다른 접수가 끼면 상한을 잠깐 넘을 수 있고(진행 중 작업
 * 수만큼), 끝난 작업이 생기면 다음 접수 때 줄어든다.</li>
 * <li>상태는 진행 중({@code CREATED}·{@code RUNNING}·{@code WAITING})인 작업만 {@link #apply}로 갱신한다. 끝난 작업은 다시 바뀌지 않는다.</li>
 * <li>모든 메서드가 한 잠금 아래에서 메모리만 만지고 I/O를 하지 않는다. AI 호출은 이 클래스 밖에서 한다.</li>
 * </ul>
 */
@Component
@EnableConfigurationProperties(AiJobProperties.class)
public class AiJobStore {

	/**
	 * 진행 중 작업만으로 꽉 차({@link #hasRoom()}이 {@code false}) 새 작업을 받지 않을 때 503 {@code AI_UNAVAILABLE}에 싣는 메시지. 인사이트·설명
	 * 초안 접수가 같은 문구를 쓴다.
	 */
	public static final String CAPACITY_MESSAGE = "AI 요청이 많아 지금은 접수할 수 없습니다. 잠시 후 다시 시도해 주세요.";

	private final AiJobProperties properties;

	private final Clock clock;

	/** 접수한 순서(= 오래된 순서). */
	private final Map<String, Entry> jobs = new LinkedHashMap<>();

	public AiJobStore(AiJobProperties properties, Clock clock) {
		this.properties = properties;
		this.clock = clock;
	}

	/** 그 작업. 없거나 보관 기간이 지났으면 비어 있다. */
	public synchronized Optional<StoredAiJob> find(String jobId) {
		purgeExpired();
		return Optional.ofNullable(this.jobs.get(jobId)).map(Entry::snapshot);
	}

	/**
	 * 같은 중복 방지 키로 접수돼 아직 끝나지 않은(진행 중) 작업. 접수한 순서가 가장 이른 것을 준다. 끝난 작업이나 보관 기간이 지난 작업은 찾지
	 * 않는다.
	 * @param dedupeKey {@link #add}에 준 키
	 */
	public synchronized Optional<StoredAiJob> findActive(String dedupeKey) {
		purgeExpired();
		return this.jobs.values()
			.stream()
			.filter((entry) -> dedupeKey.equals(entry.dedupeKey) && StoredAiJob.isActive(entry.status))
			.findFirst()
			.map(Entry::snapshot);
	}

	/**
	 * 같은 중복 방지 키로 접수돼 {@code COMPLETED}로 끝난 작업 중 가장 늦게 접수한 것. 보관 기간이 지난 작업은 찾지 않는다(인사이트 같은 날 재사용,
	 * ROC-203).
	 * @param dedupeKey {@link #add}에 준 키
	 */
	public synchronized Optional<StoredAiJob> findLatestCompleted(String dedupeKey) {
		purgeExpired();
		StoredAiJob latest = null;
		for (Entry entry : this.jobs.values()) {
			if (dedupeKey.equals(entry.dedupeKey) && entry.status == AiJobStatus.COMPLETED) {
				latest = entry.snapshot();
			}
		}
		return Optional.ofNullable(latest);
	}

	/**
	 * 새 작업을 보관할 자리가 있는지: 상한 미만이거나, 지울 수 있는 끝난 작업이 있다. 아무것도 지우지 않는다.
	 */
	public synchronized boolean hasRoom() {
		purgeExpired();
		return this.jobs.size() < this.properties.maxEntries()
				|| this.jobs.values().stream().anyMatch((entry) -> !StoredAiJob.isActive(entry.status));
	}

	/**
	 * 접수한 작업을 보관한다. 상한 이상이면 가장 오래된 끝난 작업부터 지운다. 같은 {@code jobId}가 이미 있으면(진행 중·끝난 작업 모두)
	 * 덮어쓰지 않고 아무것도 바꾸지 않는다. 덮어쓰면 다른 기업의 작업이 이 기업의 것으로 바뀔 수 있다.
	 * @param dedupeKey 같은 기업·상품·기간을 가리키는 키. 값 자체는 기업·상품 ID를 담으므로 로그에 남기지 않는다
	 * @param status AI가 접수 응답으로 준 상태
	 * @return 보관한 작업. 같은 {@code jobId}가 이미 있어 보관하지 않았으면 비어 있다
	 */
	public synchronized Optional<StoredAiJob> add(String jobId, String type, UUID companyId, String dedupeKey,
			AiJobStatus status) {
		purgeExpired();
		if (this.jobs.containsKey(jobId)) {
			return Optional.empty();
		}
		while (this.jobs.size() >= this.properties.maxEntries() && evictOldestFinished()) {
			// 지울 수 있는 끝난 작업이 없으면 멈춘다(진행 중 작업은 지우지 않는다).
		}
		Entry entry = new Entry(jobId, type, companyId, dedupeKey, status, this.clock.instant());
		this.jobs.put(jobId, entry);
		return Optional.of(entry.snapshot());
	}

	/**
	 * AI가 알려 준 상태로 작업을 갱신한다. 이미 끝난 작업이나 없는 작업은 바꾸지 않는다.
	 * @return 갱신한 뒤의 작업. 없거나 보관 기간이 지났으면 비어 있다
	 */
	public synchronized Optional<Update> apply(String jobId, AiJob ai) {
		purgeExpired();
		Entry entry = this.jobs.get(jobId);
		if (entry == null) {
			return Optional.empty();
		}
		AiJobStatus previousStatus = entry.status;
		String previousTraceId = entry.traceId;
		if (!StoredAiJob.isActive(entry.status)) {
			return Optional.of(new Update(entry.snapshot(), false, previousStatus, previousTraceId));
		}
		entry.status = ai.status();
		if (ai.traceId() != null) {
			entry.traceId = ai.traceId();
		}
		if (ai.attempts() != null) {
			entry.attempts = ai.attempts();
		}
		if (ai.status() == AiJobStatus.COMPLETED) {
			entry.result = ai.result();
			entry.completedAt = this.clock.instant();
		}
		if (ai.status() == AiJobStatus.FAILED) {
			entry.error = ai.error();
		}
		// 진행 중에서 FAILED로 바뀌는 것은 작업당 한 번뿐이라, 이 값이 true인 호출이 운영자 알림을 한 번만 보낸다.
		return Optional.of(new Update(entry.snapshot(), ai.status() == AiJobStatus.FAILED, previousStatus,
				previousTraceId));
	}

	/** 작업을 지운다. 없으면 아무것도 하지 않는다. */
	public synchronized void remove(String jobId) {
		this.jobs.remove(jobId);
	}

	/** 보관 중인 작업의 jobId 사본(보관 기간이 지난 것은 뺀다). 작업 종류별 부가 기록을 한 번에 정리할 때 쓴다. */
	public synchronized Set<String> jobIds() {
		purgeExpired();
		return Set.copyOf(this.jobs.keySet());
	}

	/** 보관 중인 작업 수(보관 기간이 지난 것은 뺀다). */
	public synchronized int size() {
		purgeExpired();
		return this.jobs.size();
	}

	private void purgeExpired() {
		Instant now = this.clock.instant();
		Iterator<Entry> iterator = this.jobs.values().iterator();
		while (iterator.hasNext()) {
			Entry entry = iterator.next();
			if (!now.isBefore(entry.createdAt.plus(this.properties.ttl()))) {
				iterator.remove();
			}
		}
	}

	private boolean evictOldestFinished() {
		Iterator<Entry> iterator = this.jobs.values().iterator();
		while (iterator.hasNext()) {
			if (!StoredAiJob.isActive(iterator.next().status)) {
				iterator.remove();
				return true;
			}
		}
		return false;
	}

	/**
	 * {@link #apply}의 결과.
	 * @param job 갱신한 뒤의 작업
	 * @param newlyFailed 이 호출에서 진행 중이던 작업이 처음 {@code FAILED}가 됐는지
	 * @param previousStatus 이 호출이 바꾸기 전 상태. 같은 잠금 안에서 읽어, 동시에 갱신해도 바뀐 것을 처음 반영한 호출만 {@code job}과 다르다
	 * (ROC-118 {@code AI_JOB_UPDATED})
	 * @param previousTraceId 이 호출이 바꾸기 전 traceId. 몰랐으면 {@code null}
	 */
	public record Update(StoredAiJob job, boolean newlyFailed, AiJobStatus previousStatus, String previousTraceId) {

	}

	/** 잠금 안에서만 읽고 쓰는 가변 값. */
	private static final class Entry {

		private final String jobId;

		private final String type;

		private final UUID companyId;

		private final String dedupeKey;

		private final Instant createdAt;

		private AiJobStatus status;

		private String traceId;

		private Integer attempts;

		private JsonNode result;

		private AiJobError error;

		private Instant completedAt;

		Entry(String jobId, String type, UUID companyId, String dedupeKey, AiJobStatus status, Instant createdAt) {
			this.jobId = jobId;
			this.type = type;
			this.companyId = companyId;
			this.dedupeKey = dedupeKey;
			this.status = status;
			this.createdAt = createdAt;
		}

		StoredAiJob snapshot() {
			return new StoredAiJob(this.jobId, this.type, this.companyId, this.status, this.traceId, this.attempts,
					this.createdAt, this.result, this.error, this.completedAt);
		}

	}

}
