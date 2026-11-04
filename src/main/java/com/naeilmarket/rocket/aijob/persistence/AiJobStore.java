package com.naeilmarket.rocket.aijob.persistence;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import com.naeilmarket.rocket.ai.client.AiJobAccepted;
import com.naeilmarket.rocket.aijob.config.AiJobProperties;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;

/**
 * AI 작업 상태·결과를 backend 메모리에 보관 기간(TTL)을 두고 임시로 두는 저장소(공통 ADR-043, Redis 없음). 재기동하면 비고, 서버를 여러
 * 대 두면 서로의 작업을 모른다(ADR에 적은 한계).
 *
 * <ul>
 * <li>보관 기간은 마지막 갱신 시각({@link AiJobEntry#updatedAt()})부터 {@code rocket.ai.job-ttl}이다. 만료 항목은 조회·생성 때
 * 지운다(스케줄러 없음).</li>
 * <li>개수 상한 {@code rocket.ai.job-max-entries}를 넘기지 않는다. 가득 차면 살아 있는 작업을 내쫓지 않고 새 작업을 429로 거절한다.
 * AI를 부르기 전에 {@link #reserve()}로 자리를 잡고, 접수가 끝나면 {@link Slot#fill}로 채운다. AI 호출은 잠금 밖에서 한다.</li>
 * <li>항목은 불변이고 갱신은 {@link #replace}(읽은 객체와 같을 때만 교체)다. 같은 작업을 동시에 갱신해도 한쪽만 저장된다.</li>
 * </ul>
 */
@Component
@EnableConfigurationProperties(AiJobProperties.class)
public class AiJobStore {

	/** backend jobId 모양. 이 모양이 아닌 값은 찾지 않고 없는 작업으로 본다. */
	public static final Pattern JOB_ID = Pattern.compile("job_[a-z0-9]{20}");

	private static final String JOB_ID_PREFIX = "job_";

	private static final int JOB_ID_RANDOM_LENGTH = 20;

	private static final char[] JOB_ID_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789".toCharArray();

	private final Map<String, AiJobEntry> jobs = new ConcurrentHashMap<>();

	/** 자리 확인·예약과 채우기를 한 줄로 세운다. 조회·만료 정리는 이 잠금을 쓰지 않는다(개수가 줄기만 한다). */
	private final Object capacityLock = new Object();

	/** AI 접수를 기다리는 예약 수. {@link #capacityLock} 아래에서만 읽고 쓴다. */
	private int reserved;

	private final SecureRandom random = new SecureRandom();

	private final AiJobProperties properties;

	private final Clock clock;

	public AiJobStore(AiJobProperties properties, Clock clock) {
		this.properties = properties;
		this.clock = clock;
	}

	/**
	 * 새 작업 자리를 하나 예약한다. AI를 부르기 전에 부른다. 예약은 {@link Slot#fill}로 채우거나 {@link Slot#close}로 돌려준다.
	 * @throws BusinessException 만료 항목을 지운 뒤에도 (보관 수 + 예약 수)가 상한 이상이면 429 {@code TOO_MANY_REQUESTS}
	 */
	public Slot reserve() {
		synchronized (this.capacityLock) {
			removeExpired(now());
			if (this.jobs.size() + this.reserved >= this.properties.jobMaxEntries()) {
				throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS);
			}
			this.reserved++;
		}
		return new Slot();
	}

	/**
	 * 만료되지 않은 작업. 모양이 틀린 jobId는 찾지 않는다. 부를 때마다 만료 항목을 지운다.
	 */
	public Optional<AiJobEntry> find(String jobId) {
		if (jobId == null || !JOB_ID.matcher(jobId).matches()) {
			return Optional.empty();
		}
		Instant now = now();
		removeExpired(now);
		return Optional.ofNullable(this.jobs.get(jobId)).filter((entry) -> !isExpired(entry, now));
	}

	/**
	 * 저장된 항목이 {@code current}와 같은 객체일 때만 {@code updated}로 바꾼다.
	 * @return 지금 저장된 항목. 바꿨으면 {@code updated}, 다른 요청이 먼저 바꿨으면 그 항목, 그 사이 지워졌으면 비어 있음
	 */
	public Optional<AiJobEntry> replace(AiJobEntry current, AiJobEntry updated) {
		if (!current.jobId().equals(updated.jobId())) {
			throw new IllegalArgumentException("jobId must not change");
		}
		// 만료는 보지 않는다. AI 조회를 기다리는 사이 보관 기간이 지났어도 아직 정리되지 않았다면 갱신해 살린다. 화면이 폴링 중인 작업이라
		// 의도한 동작이다(새 updatedAt부터 다시 센다). 이미 정리돼 지워진 항목은 되살리지 않는다(computeIfPresent).
		return Optional.ofNullable(
				this.jobs.computeIfPresent(current.jobId(), (id, stored) -> (stored == current) ? updated : stored));
	}

	/** 저장된 항목이 {@code entry}와 같은 객체일 때만 지운다. */
	public void remove(AiJobEntry entry) {
		this.jobs.computeIfPresent(entry.jobId(), (id, stored) -> (stored == entry) ? null : stored);
	}

	public Instant now() {
		return this.clock.instant();
	}

	private void removeExpired(Instant now) {
		this.jobs.values().removeIf((entry) -> isExpired(entry, now));
	}

	private boolean isExpired(AiJobEntry entry, Instant now) {
		return !now.isBefore(entry.updatedAt().plus(this.properties.jobTtl()));
	}

	private String newJobId() {
		StringBuilder id = new StringBuilder(JOB_ID_PREFIX);
		for (int i = 0; i < JOB_ID_RANDOM_LENGTH; i++) {
			id.append(JOB_ID_ALPHABET[this.random.nextInt(JOB_ID_ALPHABET.length)]);
		}
		return id.toString();
	}

	/**
	 * 예약한 자리 하나. {@link #fill}을 부르지 않고 닫으면 예약을 돌려준다. try-with-resources로 써서 AI 접수가 실패해도 자리가 남지 않게
	 * 한다.
	 */
	public final class Slot implements AutoCloseable {

		private boolean open = true;

		private Slot() {
		}

		/**
		 * AI 접수 결과로 작업을 만들어 보관한다. backend jobId를 새로 만들고 AI 작업 ID는 안에만 둔다.
		 * @param type 작업 종류(예: {@code intro_draft})
		 * @param companyId 작업을 만든 기업(토큰의 기업 ID)
		 * @param accepted AI 서버의 접수 응답
		 */
		public AiJobEntry fill(String type, UUID companyId, AiJobAccepted accepted) {
			Objects.requireNonNull(type, "type");
			Objects.requireNonNull(companyId, "companyId");
			Objects.requireNonNull(accepted, "accepted");
			synchronized (AiJobStore.this.capacityLock) {
				if (!this.open) {
					throw new IllegalStateException("slot is already used");
				}
				Instant now = now();
				AiJobEntry entry;
				do {
					entry = new AiJobEntry(newJobId(), type, companyId, accepted.jobId(), accepted.status(), null, null,
							null, now, now);
				}
				while (AiJobStore.this.jobs.putIfAbsent(entry.jobId(), entry) != null);
				release();
				return entry;
			}
		}

		@Override
		public void close() {
			synchronized (AiJobStore.this.capacityLock) {
				if (this.open) {
					release();
				}
			}
		}

		private void release() {
			this.open = false;
			AiJobStore.this.reserved--;
		}

	}

}
