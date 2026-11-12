package com.naeilmarket.rocket.imagegeneration.service;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

import com.naeilmarket.rocket.imagegeneration.config.ImageGenerationProperties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * ROC-303: 정리 작업의 스케줄링 설정. 코드에 {@code @Scheduled}가 없던 저장소라 활성화 방식을 테스트에 영향이 없게 정했다 — 테스트 설정은
 * {@code rocket.image-generation.cleanup.enabled=false}라 테스트 컨텍스트에는 스케줄이 없고, 켜면(기본) 한 번의 고정 지연 작업(기본 1시간)이 등록된다.
 * 설정 기본값·검증(하루 상한 20, 정리 24시간 등)도 여기서 확인한다.
 */
class GeneratedImageCleanupSchedulingTests {

	@Test
	@DisplayName("ROC-303: 설정 기본값은 하루 상한 20회, 정리 켜짐·1시간마다·24시간 지난 것·첫 실행 1분 뒤다")
	void defaults() {
		ImageGenerationProperties properties = bind(Map.of());

		assertThat(properties.dailyLimitPerCompany()).isEqualTo(20);
		assertThat(properties.cleanup().enabled()).isTrue();
		assertThat(properties.cleanup().interval()).isEqualTo(Duration.ofHours(1));
		assertThat(properties.cleanup().minAge()).isEqualTo(Duration.ofHours(24));
		assertThat(properties.cleanup().initialDelay()).isEqualTo(Duration.ofMinutes(1));
	}

	@Test
	@DisplayName("ROC-303: rocket.image-generation.daily-limit-per-company와 정리 설정을 바꿀 수 있다")
	void overrides() {
		ImageGenerationProperties properties = bind(Map.of("rocket.image-generation.daily-limit-per-company", "5",
				"rocket.image-generation.cleanup.enabled", "false", "rocket.image-generation.cleanup.interval", "30m",
				"rocket.image-generation.cleanup.min-age", "48h"));

		assertThat(properties.dailyLimitPerCompany()).isEqualTo(5);
		assertThat(properties.cleanup().enabled()).isFalse();
		assertThat(properties.cleanup().interval()).isEqualTo(Duration.ofMinutes(30));
		assertThat(properties.cleanup().minAge()).isEqualTo(Duration.ofHours(48));
	}

	@Test
	@DisplayName("ROC-303: 하루 상한이 1보다 작거나 정리 주기·기준 시간이 0 이하면 기동하지 않는다")
	void invalidValuesFailStartup() {
		assertThatThrownBy(() -> bind(Map.of("rocket.image-generation.daily-limit-per-company", "0")))
			.isInstanceOf(BindException.class);
		assertThatThrownBy(() -> bind(Map.of("rocket.image-generation.cleanup.interval", "0s")))
			.isInstanceOf(BindException.class);
		assertThatThrownBy(() -> bind(Map.of("rocket.image-generation.cleanup.min-age", "0s")))
			.isInstanceOf(BindException.class);
		assertThatThrownBy(() -> bind(Map.of("rocket.image-generation.cleanup.initial-delay", "-1s")))
			.isInstanceOf(BindException.class);
	}

	@Test
	@DisplayName("ROC-303: 켜면(기본) 정리 작업이 고정 지연 작업 하나로 등록되고 주기는 설정값이다")
	void registersOneFixedDelayTaskWhenEnabled() {
		new ApplicationContextRunner().withUserConfiguration(GeneratedImageCleanupScheduling.class)
			.withBean(GeneratedImageCleaner.class, () -> mock(GeneratedImageCleaner.class))
			.withPropertyValues("rocket.image-generation.cleanup.interval=30m")
			.run((context) -> {
				assertThat(context).hasNotFailed();
				ScheduledTaskHolder holder = context.getBean(ScheduledTaskHolder.class);
				List<FixedDelayTask> tasks = holder.getScheduledTasks()
					.stream()
					.map(ScheduledTask::getTask)
					.filter(FixedDelayTask.class::isInstance)
					.map(FixedDelayTask.class::cast)
					.collect(Collectors.toList());
				assertThat(tasks).hasSize(1);
				assertThat(tasks.get(0).getIntervalDuration()).isEqualTo(Duration.ofMinutes(30));
				assertThat(tasks.get(0).getInitialDelayDuration()).isEqualTo(Duration.ofMinutes(1));
			});
	}

	@Test
	@DisplayName("ROC-303: rocket.image-generation.cleanup.enabled=false면 스케줄링 설정을 만들지 않는다")
	void notRegisteredWhenDisabled() {
		new ApplicationContextRunner().withUserConfiguration(GeneratedImageCleanupScheduling.class)
			.withBean(GeneratedImageCleaner.class, () -> mock(GeneratedImageCleaner.class))
			.withPropertyValues("rocket.image-generation.cleanup.enabled=false")
			.run((context) -> {
				assertThat(context).hasNotFailed();
				assertThat(context).doesNotHaveBean(GeneratedImageCleanupScheduling.class);
				assertThat(context).doesNotHaveBean(ScheduledTaskHolder.class);
			});
	}

	private static ImageGenerationProperties bind(Map<String, String> properties) {
		return new Binder(new MapConfigurationPropertySource(properties)).bindOrCreate("rocket.image-generation",
				ImageGenerationProperties.class);
	}

}
