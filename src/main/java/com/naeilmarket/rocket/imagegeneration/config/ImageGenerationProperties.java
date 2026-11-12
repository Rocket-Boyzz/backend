package com.naeilmarket.rocket.imagegeneration.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 대표 이미지 생성 설정({@code rocket.image-generation.*}, ROC-303, ai ADR 2026-11-12 대표 이미지 생성 §3·§5). 그룹당 최대 횟수(3)·진행 중
 * 판단 시간(10분)은 ADR이 정한 값이라 설정이 아니라 {@code ImageGenerationLimits}의 상수다.
 *
 * @param dailyLimitPerCompany 기업 하루(Asia/Seoul) 상한. 새 그룹을 만들어 그룹당 횟수를 우회하는 것을 막는 안전장치다(20회 ≈ $1, 비용 기준
 * 잠정값). 1보다 작으면 기동하지 않는다
 * @param cleanup 적용하지 않은 생성 이미지 정리 작업
 */
@ConfigurationProperties(prefix = "rocket.image-generation")
public record ImageGenerationProperties(@DefaultValue("20") int dailyLimitPerCompany,
		@DefaultValue Cleanup cleanup) {

	public ImageGenerationProperties {
		if (dailyLimitPerCompany < 1) {
			throw new IllegalArgumentException("rocket.image-generation.daily-limit-per-company must be at least 1");
		}
	}

	/**
	 * 정리 작업 설정({@code rocket.image-generation.cleanup.*}).
	 * @param enabled 스케줄 실행 여부. 테스트는 끄고 {@code GeneratedImageCleaner#cleanup}을 직접 부른다
	 * @param interval 실행 간격(앞 실행이 끝난 뒤부터 센다). 0 이하면 기동하지 않는다
	 * @param minAge 만든 지 이 시간이 지난 이미지만 지운다. 새로 생성할 때 이전 생성 이미지를 바로 지우지 않고 기업이 앞 결과로 돌아갈 수 있게
	 * 두는 시간이다(BE 작업 보관 24시간과 같다). 0 이하면 기동하지 않는다
	 * @param initialDelay 기동 뒤 첫 실행까지의 시간. 음수면 기동하지 않는다
	 */
	public record Cleanup(@DefaultValue("true") boolean enabled, @DefaultValue("1h") Duration interval,
			@DefaultValue("24h") Duration minAge, @DefaultValue("1m") Duration initialDelay) {

		public Cleanup {
			if (interval == null || interval.isNegative() || interval.isZero()) {
				throw new IllegalArgumentException("rocket.image-generation.cleanup.interval must be greater than zero");
			}
			if (minAge == null || minAge.isNegative() || minAge.isZero()) {
				throw new IllegalArgumentException("rocket.image-generation.cleanup.min-age must be greater than zero");
			}
			if (initialDelay == null || initialDelay.isNegative()) {
				throw new IllegalArgumentException(
						"rocket.image-generation.cleanup.initial-delay must not be negative");
			}
		}

	}

}
