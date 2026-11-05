package com.naeilmarket.rocket.ideaanalysis.service;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.job.store.AiJobProperties;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;
import com.naeilmarket.rocket.ideaanalysis.service.IdeaAnalysisRecords.JobRecord;
import com.naeilmarket.rocket.ideaanalysis.service.IdeaAnalysisRecords.NaverStage;
import com.naeilmarket.rocket.support.MutableClock;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-195: 1차 분석 작업별 메모리 기록의 정리와 단계 전이. 보관소에서 사라졌거나 보관 기간이 지난 작업의 기록은 새 기록을 넣을 때 지운다.
 */
class IdeaAnalysisRecordsTests {

	private static final Instant NOW = Instant.parse("2026-11-04T03:00:00Z");

	private final MutableClock clock = new MutableClock();

	private AiJobStore store;

	private IdeaAnalysisRecords records;

	@BeforeEach
	void setUp() {
		this.clock.fixAt(NOW);
		AiJobProperties properties = new AiJobProperties(Duration.ofHours(24), 10);
		this.store = new AiJobStore(properties, this.clock);
		this.records = new IdeaAnalysisRecords(this.store, properties, this.clock);
	}

	@Test
	@DisplayName("ROC-195: 보관소에서 지워진 작업과 보관 기간이 지난 작업의 기록은 새 기록을 넣을 때 지운다")
	void purgeFollowsStore() {
		String kept = add();
		String removed = add();
		this.store.remove(removed);

		add();

		assertThat(this.records.stage(kept)).contains(NaverStage.NOT_STARTED);
		assertThat(this.records.stage(removed)).isEmpty();

		this.clock.fixAt(NOW.plus(Duration.ofHours(24)));
		String fresh = add();
		assertThat(this.records.stage(kept)).isEmpty();
		assertThat(this.records.size()).isEqualTo(1);
		assertThat(this.records.stage(fresh)).isPresent();
	}

	@Test
	@DisplayName("ROC-195: 다음 시도 시각 전에는 시작하지 않고, 시작은 한 번만 이기며, GAVE_UP은 한 번만 바뀐 것으로 센다")
	void stageTransitions() {
		JobRecord record = this.records.find(add()).orElseThrow();

		assertThat(record.tryStart(NOW)).isTrue();
		assertThat(record.tryStart(NOW)).isFalse();
		record.retryAt(NOW.plusSeconds(4));
		assertThat(record.tryStart(NOW.plusSeconds(3))).isFalse();
		assertThat(record.tryStart(NOW.plusSeconds(4))).isTrue();
		record.release();
		assertThat(record.stage()).isEqualTo(NaverStage.NOT_STARTED);
		assertThat(record.giveUp()).isTrue();
		assertThat(record.giveUp()).isFalse();
		assertThat(record.tryStart(NOW.plusSeconds(100))).isFalse();
	}

	private String add() {
		String jobId = "ai-idea-" + UUID.randomUUID();
		this.store.add(jobId, "idea_analysis", UUID.randomUUID(), "k-" + jobId, AiJobStatus.WAITING);
		this.records.add(jobId, "소개");
		return jobId;
	}

}
