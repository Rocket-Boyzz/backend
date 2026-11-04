package com.naeilmarket.rocket.aijob.config;

import java.time.Duration;
import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ROC-196: AI 작업 메모리 저장소 설정({@code rocket.ai.job-*}). 기본값과 0 이하 값의 기동 실패를 확인한다.
 */
class AiJobPropertiesTests {

	@Test
	@DisplayName("ROC-196: application.properties 기본값은 보관 기간 1시간·상한 10000개다")
	void applicationPropertiesDefaults() throws Exception {
		AiJobProperties properties = bind(Map.of());

		assertThat(properties.jobTtl()).isEqualTo(Duration.ofHours(1));
		assertThat(properties.jobMaxEntries()).isEqualTo(10000);
	}

	@Test
	@DisplayName("ROC-196: 설정에 없으면 같은 기본값(1시간·10000개)을 쓴다")
	void annotationDefaults() {
		Binder binder = new Binder(ConfigurationPropertySources.from(new MutablePropertySources()));
		AiJobProperties properties = binder.bindOrCreate("rocket.ai", AiJobProperties.class);

		assertThat(properties.jobTtl()).isEqualTo(Duration.ofHours(1));
		assertThat(properties.jobMaxEntries()).isEqualTo(10000);
	}

	@Test
	@DisplayName("ROC-196: 보관 기간·상한이 0 이하면 기동하지 않는다")
	void rejectsNonPositiveValues() {
		assertThatThrownBy(() -> bind(Map.of("rocket.ai.job-ttl", "0s"))).isInstanceOf(BindException.class)
			.rootCause()
			.hasMessageContaining("rocket.ai.job-ttl");
		assertThatThrownBy(() -> bind(Map.of("rocket.ai.job-ttl", "-1m"))).isInstanceOf(BindException.class);
		assertThatThrownBy(() -> bind(Map.of("rocket.ai.job-max-entries", "0"))).isInstanceOf(BindException.class)
			.rootCause()
			.hasMessageContaining("rocket.ai.job-max-entries");
		assertThatThrownBy(() -> new AiJobProperties(Duration.ofMinutes(1), -1))
			.isInstanceOf(IllegalStateException.class);
	}

	/** main의 application.properties 위에 {@code overrides}를 얹어 바인딩한다. */
	private static AiJobProperties bind(Map<String, Object> overrides) throws Exception {
		Properties loaded = PropertiesLoaderUtils.loadAllProperties("application.properties");
		MutablePropertySources sources = new MutablePropertySources();
		sources.addLast(new MapPropertySource("overrides", overrides));
		sources.addLast(new PropertiesPropertySource("application", loaded));
		Binder binder = new Binder(ConfigurationPropertySources.from(sources));
		return binder.bindOrCreate("rocket.ai", AiJobProperties.class);
	}

}
