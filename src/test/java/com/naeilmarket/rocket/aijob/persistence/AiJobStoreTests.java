package com.naeilmarket.rocket.aijob.persistence;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.naeilmarket.rocket.ai.client.AiJob;
import com.naeilmarket.rocket.ai.client.AiJobAccepted;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.aijob.config.AiJobProperties;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.support.MutableClock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ROC-196: AI 작업 메모리 저장소(공통 ADR-043). 보관 기간은 마지막 갱신 시각부터, 개수 상한은 예약을 포함해 세고 가득 차면 살아 있는
 * 작업을 내쫓지 않고 거절하는지 확인한다.
 */
class AiJobStoreTests {

	private static final Instant T0 = Instant.parse("2026-11-04T01:00:00Z");

	private static final Duration TTL = Duration.ofMinutes(10);

	private final MutableClock clock = new MutableClock();

	private AiJobStore store;

	@BeforeEach
	void setUp() {
		this.clock.fixAt(T0);
		this.store = new AiJobStore(new AiJobProperties(TTL, 2), this.clock);
	}

	@Test
	@DisplayName("ROC-196: 채운 작업은 job_ + 영소문자·숫자 20자 ID로 찾을 수 있고 AI 작업 ID·기업·종류·접수 시각을 담는다")
	void fillCreatesBackendJobId() {
		UUID companyId = UUID.randomUUID();
		AiJobEntry entry = fill(companyId, "ai-1");

		assertThat(entry.jobId()).matches("job_[a-z0-9]{20}");
		assertThat(entry.aiJobId()).isEqualTo("ai-1");
		assertThat(entry.companyId()).isEqualTo(companyId);
		assertThat(entry.type()).isEqualTo("intro_draft");
		assertThat(entry.status()).isEqualTo(AiJobStatus.CREATED);
		assertThat(entry.traceId()).isNull();
		assertThat(entry.createdAt()).isEqualTo(T0);
		assertThat(entry.updatedAt()).isEqualTo(T0);
		assertThat(this.store.find(entry.jobId())).containsSame(entry);
		assertThat(fill(companyId, "ai-2").jobId()).isNotEqualTo(entry.jobId());
	}

	@Test
	@DisplayName("ROC-196: 모양이 틀린 jobId는 찾지 않는다")
	void malformedJobIdIsNotFound() {
		AiJobEntry entry = fill(UUID.randomUUID(), "ai-1");

		assertThat(this.store.find(null)).isEmpty();
		assertThat(this.store.find("ai-1")).isEmpty();
		assertThat(this.store.find(entry.jobId().toUpperCase())).isEmpty();
		assertThat(this.store.find(entry.jobId() + "a")).isEmpty();
	}

	@Test
	@DisplayName("ROC-196: 마지막 갱신 시각부터 보관 기간이 지나면 찾을 수 없고, 갱신하면 그때부터 다시 센다")
	void expiresFromLastUpdate() {
		AiJobEntry entry = fill(UUID.randomUUID(), "ai-1");

		this.clock.fixAt(T0.plus(TTL).minusSeconds(1));
		assertThat(this.store.find(entry.jobId())).isPresent();
		AiJobEntry running = entry.refreshedWith(
				new AiJob("ai-1", "intro_draft", AiJobStatus.RUNNING, "run-1", 1, null, null), this.clock.instant());
		assertThat(this.store.replace(entry, running)).containsSame(running);

		this.clock.fixAt(T0.plus(TTL).plus(Duration.ofMinutes(5)));
		assertThat(this.store.find(entry.jobId())).containsSame(running);

		this.clock.fixAt(running.updatedAt().plus(TTL));
		assertThat(this.store.find(entry.jobId())).isEmpty();
	}

	@Test
	@DisplayName("ROC-196: 가득 차면 429 TOO_MANY_REQUESTS이고 살아 있는 작업은 지우지 않는다. 만료 항목은 자리를 잡을 때 지운다")
	void rejectsWhenFullAndPurgesExpired() {
		AiJobEntry first = fill(UUID.randomUUID(), "ai-1");
		this.clock.fixAt(T0.plusSeconds(30));
		AiJobEntry second = fill(UUID.randomUUID(), "ai-2");

		assertThatThrownBy(this.store::reserve).isInstanceOfSatisfying(BusinessException.class,
				(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS));
		assertThat(this.store.find(first.jobId())).isPresent();
		assertThat(this.store.find(second.jobId())).isPresent();

		// 첫 작업만 만료되면 그 자리를 새 작업이 쓴다.
		this.clock.fixAt(T0.plus(TTL));
		AiJobEntry third = fill(UUID.randomUUID(), "ai-3");
		assertThat(this.store.find(first.jobId())).isEmpty();
		assertThat(this.store.find(second.jobId())).isPresent();
		assertThat(this.store.find(third.jobId())).isPresent();
	}

	@Test
	@DisplayName("ROC-196: AI 접수를 기다리는 예약도 개수에 넣고, 채우지 않고 닫으면 자리를 돌려준다")
	void reservationsCountAndRelease() {
		AiJobStore.Slot one = this.store.reserve();
		AiJobStore.Slot two = this.store.reserve();
		assertThatThrownBy(this.store::reserve).isInstanceOf(BusinessException.class);

		one.close();
		two.fill("intro_draft", UUID.randomUUID(), accepted("ai-2"));
		two.close();
		AiJobStore.Slot three = this.store.reserve();
		assertThatThrownBy(this.store::reserve).isInstanceOf(BusinessException.class);
		three.close();
		assertThatThrownBy(() -> three.fill("intro_draft", UUID.randomUUID(), accepted("ai-3")))
			.isInstanceOf(IllegalStateException.class);
	}

	@Test
	@DisplayName("ROC-196: 교체·삭제는 저장된 항목이 읽은 객체와 같을 때만 한다")
	void replaceAndRemoveOnlyWhenUnchanged() {
		AiJobEntry entry = fill(UUID.randomUUID(), "ai-1");
		AiJob runningJob = new AiJob("ai-1", "intro_draft", AiJobStatus.RUNNING, null, null, null, null);
		AiJobEntry first = entry.refreshedWith(runningJob, T0.plusSeconds(1));
		AiJobEntry second = entry.refreshedWith(runningJob, T0.plusSeconds(2));

		assertThat(this.store.replace(entry, first)).containsSame(first);
		assertThat(this.store.replace(entry, second)).containsSame(first);

		this.store.remove(entry);
		assertThat(this.store.find(entry.jobId())).containsSame(first);
		this.store.remove(first);
		assertThat(this.store.find(entry.jobId())).isEmpty();
		assertThat(this.store.replace(first, second)).isEmpty();
	}

	@Test
	@DisplayName("ROC-196: 항목의 문자열 표현에 결과 본문을 넣지 않는다")
	void toStringHidesResult() {
		AiJobEntry entry = fill(UUID.randomUUID(), "ai-1");
		AiJobEntry completed = entry.refreshedWith(new AiJob("ai-1", "intro_draft", AiJobStatus.COMPLETED, "run-1",
				null, tools.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("description", "비밀 초안"),
				null), T0);

		assertThat(completed.toString()).contains("hasResult=true").doesNotContain("비밀 초안");
	}

	private AiJobEntry fill(UUID companyId, String aiJobId) {
		try (AiJobStore.Slot slot = this.store.reserve()) {
			return slot.fill("intro_draft", companyId, accepted(aiJobId));
		}
	}

	private static AiJobAccepted accepted(String aiJobId) {
		return new AiJobAccepted(aiJobId, "intro_draft", AiJobStatus.CREATED);
	}

}
