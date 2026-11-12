package com.naeilmarket.rocket.imagegeneration.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

import com.naeilmarket.rocket.imagegeneration.config.ImageGenerationProperties;

/**
 * 적용하지 않은 생성 이미지 정리({@link GeneratedImageCleaner})를 1시간마다 돌린다(ROC-303).
 *
 * <p>
 * 이 저장소의 첫 스케줄 작업이라 활성화 방식을 테스트에 영향이 없게 정했다: {@code @Scheduled} 애너테이션 대신
 * {@link SchedulingConfigurer}로 고정 지연 작업({@code rocket.image-generation.cleanup.interval}, 기본 1시간, 첫 실행은
 * {@code initial-delay} 뒤)을 하나만 등록한다. 그래서 기간을 {@code Duration} 설정 그대로 받는다. {@code @EnableScheduling}이 이 설정에만
 * 붙어 있고 {@code rocket.image-generation.cleanup.enabled=false}면 설정 자체가 만들어지지 않아 스케줄러가 뜨지 않는다. 테스트 설정이 그렇게
 * 꺼 두고 {@link GeneratedImageCleaner#cleanup()}을 직접 부른다. 고정 지연이라 앞 실행이 끝나기 전에 다음 실행이 시작되지 않는다. 서버가 둘이면 둘 다
 * 돌지만 이미지마다 행 잠금으로 직렬화돼 같은 이미지를 두 번 지우지 않는다.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "rocket.image-generation.cleanup", name = "enabled", havingValue = "true",
		matchIfMissing = true)
@EnableConfigurationProperties(ImageGenerationProperties.class)
@EnableScheduling
public class GeneratedImageCleanupScheduling implements SchedulingConfigurer {

	private static final Logger logger = LoggerFactory.getLogger(GeneratedImageCleanupScheduling.class);

	private final GeneratedImageCleaner cleaner;

	private final ImageGenerationProperties properties;

	public GeneratedImageCleanupScheduling(GeneratedImageCleaner cleaner, ImageGenerationProperties properties) {
		this.cleaner = cleaner;
		this.properties = properties;
	}

	@Override
	public void configureTasks(ScheduledTaskRegistrar registrar) {
		ImageGenerationProperties.Cleanup cleanup = this.properties.cleanup();
		registrar.addFixedDelayTask(new FixedDelayTask(this::runCleanup, cleanup.interval(), cleanup.initialDelay()));
	}

	// 예외가 나도 다음 주기에 다시 돌게 여기서 막는다. 이미지별 실패는 cleaner가 이미 ERROR 로그로 남긴다.
	private void runCleanup() {
		try {
			this.cleaner.cleanup();
		}
		catch (RuntimeException ex) {
			logger.error("Generated product image cleanup failed; will retry on the next run", ex);
		}
	}

}
