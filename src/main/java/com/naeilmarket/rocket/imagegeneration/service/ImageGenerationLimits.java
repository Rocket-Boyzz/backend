package com.naeilmarket.rocket.imagegeneration.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import com.naeilmarket.rocket.imagegeneration.persistence.ImageGeneration;
import com.naeilmarket.rocket.imagegeneration.persistence.ImageGenerationStatus;

/**
 * 대표 이미지 생성 요청의 횟수·상한·진행 중 판정(ROC-303, ai ADR 2026-11-12 대표 이미지 생성 §3). DB·시계를 모르는 순수 규칙이라 단위 테스트로
 * 확인한다.
 *
 * <ul>
 * <li>횟수를 세는 단위는 생성 그룹이다. 최대 {@value #MAX_ATTEMPTS}회(처음 1회 + 재시도 2회)이고 {@code failed}가 아닌 시도만 센다.</li>
 * <li>{@code requested}인 채로 {@link #IN_PROGRESS_WINDOW}(10분)이 지난 시도는 실패로 본다(BE는 FE가 조회할 때만 결과를 확인하므로, 창을 닫았거나
 * 서버가 재시작되면 기록이 {@code requested}로 남는다). 횟수·진행 중 검사에서 뺀다.</li>
 * <li>입력이 바뀌어야 재시도한다: 그룹의 마지막 <b>완료된</b> 시도(시도한 순서 기준)와 입력 지문이 같으면 거절한다. 실패한 시도와는 비교하지
 * 않는다.</li>
 * <li>검사 순서(앞에서 걸린 하나만): {@link Rejection#LIMIT} → {@link Rejection#UNCHANGED} → {@link Rejection#DAILY_LIMIT} →
 * {@link Rejection#IN_PROGRESS}.</li>
 * </ul>
 */
public final class ImageGenerationLimits {

	/** 그룹당 최대 시도 횟수(처음 1회 + 재시도 2회). */
	public static final int MAX_ATTEMPTS = 3;

	/** requested가 이 시간 안이면 진행 중, 이 시간이 지나면(정확히 같아도) 실패로 본다. AI 생성 상한 180초에 여유를 더한 값이다. */
	public static final Duration IN_PROGRESS_WINDOW = Duration.ofMinutes(10);

	/** 요청을 거절하는 사유. */
	public enum Rejection {

		/** 그룹의 3회를 모두 썼다. 409 {@code IMAGE_GENERATION_LIMIT}. */
		LIMIT,
		/** 마지막 완료된 시도와 입력이 같다. 409 {@code IMAGE_INPUT_UNCHANGED}. */
		UNCHANGED,
		/** 기업의 오늘 상한을 모두 썼다. 429 {@code IMAGE_GENERATION_DAILY_LIMIT}. */
		DAILY_LIMIT,
		/** 같은 그룹에 진행 중 시도가 있다. 409 {@code IMAGE_GENERATION_IN_PROGRESS}. */
		IN_PROGRESS

	}

	private ImageGenerationLimits() {
	}

	/** {@code requested}로 {@link #IN_PROGRESS_WINDOW}가 지난 시도(실패로 본다). */
	public static boolean isExpired(ImageGeneration attempt, Instant now) {
		return attempt.status() == ImageGenerationStatus.REQUESTED
				&& !attempt.createdAt().isAfter(now.minus(IN_PROGRESS_WINDOW));
	}

	/** 횟수에 넣는 시도: {@code failed}가 아니고, 10분이 지난 {@code requested}도 아니다. */
	public static boolean countsAsAttempt(ImageGeneration attempt, Instant now) {
		return attempt.status() != ImageGenerationStatus.FAILED && !isExpired(attempt, now);
	}

	/** 그룹에서 횟수에 넣는 시도의 수. */
	public static int countedAttempts(List<ImageGeneration> groupAttempts, Instant now) {
		return (int) groupAttempts.stream().filter((attempt) -> countsAsAttempt(attempt, now)).count();
	}

	/**
	 * 요청을 거절할 사유. 없으면 접수할 수 있다.
	 * @param groupAttempts 같은 기업·같은 그룹의 기록 전부(순서 무관)
	 * @param dailyCount 기업의 오늘(Asia/Seoul) 요청 수 전체. 그룹 횟수와 달리 {@code failed}·10분 지난 {@code requested}도 센 값이다(사용자
	 * 결정 2026-11-12: 하루 상한은 새 그룹 우회와 결과 미조회 반복을 막는 안전장치라 모든 요청을 센다)
	 * @param dailyLimit 기업 하루 상한
	 * @param inputHash 이번 요청의 입력 지문
	 */
	public static Optional<Rejection> check(List<ImageGeneration> groupAttempts, int dailyCount, int dailyLimit,
			String inputHash, Instant now) {
		if (countedAttempts(groupAttempts, now) >= MAX_ATTEMPTS) {
			return Optional.of(Rejection.LIMIT);
		}
		boolean unchanged = groupAttempts.stream()
			.filter((attempt) -> attempt.status() == ImageGenerationStatus.COMPLETED)
			.max(Comparator.comparing(ImageGeneration::createdAt))
			.map((last) -> last.inputHash().equals(inputHash))
			.orElse(false);
		if (unchanged) {
			return Optional.of(Rejection.UNCHANGED);
		}
		if (dailyCount >= dailyLimit) {
			return Optional.of(Rejection.DAILY_LIMIT);
		}
		boolean inProgress = groupAttempts.stream()
			.anyMatch((attempt) -> attempt.status() == ImageGenerationStatus.REQUESTED && !isExpired(attempt, now));
		return inProgress ? Optional.of(Rejection.IN_PROGRESS) : Optional.empty();
	}

}
