package com.naeilmarket.rocket.imagegeneration.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.naeilmarket.rocket.imagegeneration.persistence.ImageGeneration;
import com.naeilmarket.rocket.imagegeneration.persistence.ImageGenerationStatus;
import com.naeilmarket.rocket.imagegeneration.service.ImageGenerationLimits.Rejection;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-303: 그룹당 3회(failed가 아닌 시도만, requested로 10분이 지난 시도는 실패로 본다), 입력이 바뀌어야 재시도(마지막 완료된 시도와 지문 비교), 기업 하루
 * 상한, 진행 중 중복, 그리고 앞에서 걸린 하나만 응답하는 검사 순서(LIMIT → UNCHANGED → DAILY_LIMIT → IN_PROGRESS)를 DB 없이 확인한다.
 */
class ImageGenerationLimitsTests {

	private static final Instant NOW = Instant.parse("2026-11-12T03:00:00Z");

	private static final String HASH = "hash-current";

	private static final String OTHER = "hash-other";

	private static final int DAILY_LIMIT = 20;

	@Test
	@DisplayName("ROC-303: 시도가 없으면 거절하지 않고 센 횟수는 0이다")
	void firstAttempt() {
		assertThat(check(List.of(), 0)).isEmpty();
		assertThat(ImageGenerationLimits.countedAttempts(List.of(), NOW)).isZero();
	}

	@Test
	@DisplayName("ROC-303: failed가 아닌 시도가 3개면 LIMIT이고, 진행 중(requested)·완료(completed)를 모두 센다")
	void limitReachedCountsRequestedAndCompleted() {
		List<ImageGeneration> attempts = List.of(attempt(ImageGenerationStatus.COMPLETED, OTHER, minutesAgo(90)),
				attempt(ImageGenerationStatus.COMPLETED, "h2", minutesAgo(60)),
				attempt(ImageGenerationStatus.REQUESTED, "h3", minutesAgo(1)));

		assertThat(ImageGenerationLimits.countedAttempts(attempts, NOW)).isEqualTo(3);
		assertThat(check(attempts, 0)).contains(Rejection.LIMIT);
	}

	@Test
	@DisplayName("ROC-303: failed 시도는 횟수에 넣지 않아 실패 2번과 완료 2번이어도 3번째를 할 수 있다")
	void failedAttemptsAreNotCounted() {
		List<ImageGeneration> attempts = List.of(attempt(ImageGenerationStatus.FAILED, OTHER, minutesAgo(200)),
				attempt(ImageGenerationStatus.COMPLETED, "h2", minutesAgo(100)),
				attempt(ImageGenerationStatus.FAILED, "h3", minutesAgo(80)),
				attempt(ImageGenerationStatus.COMPLETED, "h4", minutesAgo(60)));

		assertThat(ImageGenerationLimits.countedAttempts(attempts, NOW)).isEqualTo(2);
		assertThat(check(attempts, 0)).isEmpty();
	}

	@Test
	@DisplayName("ROC-303: requested로 10분이 지난 시도는 실패로 보아 횟수·진행 중 검사에서 뺀다(정확히 10분도 지난 것)")
	void staleRequestedIsTreatedAsFailed() {
		ImageGeneration nineMinutes = attempt(ImageGenerationStatus.REQUESTED, OTHER, minutesAgo(9));
		ImageGeneration tenMinutes = attempt(ImageGenerationStatus.REQUESTED, OTHER, NOW.minus(Duration.ofMinutes(10)));
		ImageGeneration elevenMinutes = attempt(ImageGenerationStatus.REQUESTED, OTHER, minutesAgo(11));

		assertThat(ImageGenerationLimits.isExpired(nineMinutes, NOW)).isFalse();
		assertThat(ImageGenerationLimits.isExpired(tenMinutes, NOW)).isTrue();
		assertThat(ImageGenerationLimits.isExpired(elevenMinutes, NOW)).isTrue();
		assertThat(ImageGenerationLimits.isExpired(attempt(ImageGenerationStatus.COMPLETED, OTHER, minutesAgo(500)),
				NOW))
			.isFalse();

		assertThat(ImageGenerationLimits.countedAttempts(List.of(tenMinutes, elevenMinutes), NOW)).isZero();
		assertThat(check(List.of(tenMinutes, elevenMinutes), 0)).isEmpty();
		assertThat(check(List.of(nineMinutes), 0)).contains(Rejection.IN_PROGRESS);
	}

	@Test
	@DisplayName("ROC-303: 마지막 완료된 시도와 지문이 같으면 UNCHANGED, 다르면 통과한다")
	void unchangedInputIsRejected() {
		List<ImageGeneration> same = List.of(attempt(ImageGenerationStatus.COMPLETED, HASH, minutesAgo(30)));
		List<ImageGeneration> changed = List.of(attempt(ImageGenerationStatus.COMPLETED, OTHER, minutesAgo(30)));

		assertThat(check(same, 0)).contains(Rejection.UNCHANGED);
		assertThat(check(changed, 0)).isEmpty();
	}

	@Test
	@DisplayName("ROC-303: 비교 대상은 마지막 완료된 시도 하나뿐이다. 그 앞의 완료 시도와 지문이 같아도 통과한다")
	void onlyTheLastCompletedAttemptIsCompared() {
		ImageGeneration older = attempt(ImageGenerationStatus.COMPLETED, HASH, minutesAgo(90));
		ImageGeneration latest = attempt(ImageGenerationStatus.COMPLETED, OTHER, minutesAgo(30));

		assertThat(check(List.of(older, latest), 0)).isEmpty();
		// 목록 순서가 뒤섞여도 시각으로 마지막을 찾는다.
		assertThat(check(List.of(latest, older), 0)).isEmpty();
	}

	@Test
	@DisplayName("ROC-303: 실패한 시도·아직 끝나지 않은(10분 지난 requested) 시도와는 지문을 비교하지 않는다(같은 입력으로 다시 시도 가능)")
	void failedAndStaleRequestedAreNotComparedForFingerprint() {
		List<ImageGeneration> failed = List.of(attempt(ImageGenerationStatus.FAILED, HASH, minutesAgo(30)));
		List<ImageGeneration> staleRequested = List.of(attempt(ImageGenerationStatus.REQUESTED, HASH, minutesAgo(30)));

		assertThat(check(failed, 0)).isEmpty();
		assertThat(check(staleRequested, 0)).isEmpty();
	}

	@Test
	@DisplayName("ROC-303: 기업의 오늘 시도 수가 하루 상한 이상이면 DAILY_LIMIT, 미만이면 통과한다")
	void dailyLimit() {
		assertThat(check(List.of(), DAILY_LIMIT - 1)).isEmpty();
		assertThat(check(List.of(), DAILY_LIMIT)).contains(Rejection.DAILY_LIMIT);
		assertThat(check(List.of(), DAILY_LIMIT + 5)).contains(Rejection.DAILY_LIMIT);
	}

	@Test
	@DisplayName("ROC-303: 하루 상한 횟수는 호출하는 쪽이 센 전체 요청 수다. 이 그룹의 시도가 모두 실패·10분 지난 requested여도 상한을 넘으면 DAILY_LIMIT이다")
	void dailyLimitIsIndependentOfGroupAttemptCounting() {
		List<ImageGeneration> attempts = List.of(attempt(ImageGenerationStatus.FAILED, OTHER, minutesAgo(200)),
				attempt(ImageGenerationStatus.REQUESTED, "h2", minutesAgo(60)));

		assertThat(ImageGenerationLimits.countedAttempts(attempts, NOW)).isZero();
		assertThat(check(attempts, DAILY_LIMIT)).contains(Rejection.DAILY_LIMIT);
		assertThat(check(attempts, DAILY_LIMIT - 1)).isEmpty();
	}

	@Test
	@DisplayName("ROC-303: 10분 안의 requested가 있으면 IN_PROGRESS다")
	void inProgress() {
		assertThat(check(List.of(attempt(ImageGenerationStatus.REQUESTED, OTHER, minutesAgo(2))), 0))
			.contains(Rejection.IN_PROGRESS);
	}

	@Test
	@DisplayName("ROC-303: 검사 순서는 LIMIT → UNCHANGED → DAILY_LIMIT → IN_PROGRESS이고 앞에서 걸린 하나만 돌려준다")
	void checkOrder() {
		ImageGeneration done1 = attempt(ImageGenerationStatus.COMPLETED, HASH, minutesAgo(50));
		ImageGeneration done2 = attempt(ImageGenerationStatus.COMPLETED, HASH, minutesAgo(40));
		ImageGeneration running = attempt(ImageGenerationStatus.REQUESTED, "h3", minutesAgo(1));

		// 모두 걸리는 상황: 3회 소진 + 같은 지문 + 하루 상한 + 진행 중
		assertThat(check(List.of(done1, done2, running), DAILY_LIMIT)).contains(Rejection.LIMIT);

		// 3회는 아니고 같은 지문 + 하루 상한 + 진행 중
		List<ImageGeneration> sameAndRunning = List.of(done2, running);
		assertThat(check(sameAndRunning, DAILY_LIMIT)).contains(Rejection.UNCHANGED);
		assertThat(check(sameAndRunning, 0)).contains(Rejection.UNCHANGED);

		// 같은 지문이 아니고 하루 상한 + 진행 중
		List<ImageGeneration> differentAndRunning = List
			.of(attempt(ImageGenerationStatus.COMPLETED, OTHER, minutesAgo(40)), running);
		assertThat(check(differentAndRunning, DAILY_LIMIT)).contains(Rejection.DAILY_LIMIT);
		assertThat(check(differentAndRunning, 0)).contains(Rejection.IN_PROGRESS);
	}

	private static Optional<Rejection> check(List<ImageGeneration> attempts, int dailyCount) {
		return ImageGenerationLimits.check(attempts, dailyCount, DAILY_LIMIT, HASH, NOW);
	}

	private static Instant minutesAgo(long minutes) {
		return NOW.minus(Duration.ofMinutes(minutes));
	}

	private static ImageGeneration attempt(ImageGenerationStatus status, String hash, Instant createdAt) {
		return new ImageGeneration(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), hash,
				"job-" + UUID.randomUUID(), status, null, createdAt,
				(status == ImageGenerationStatus.COMPLETED) ? createdAt.plusSeconds(60) : null);
	}

}
