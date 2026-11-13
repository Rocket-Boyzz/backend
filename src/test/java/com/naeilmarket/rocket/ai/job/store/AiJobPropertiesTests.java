package com.naeilmarket.rocket.ai.job.store;

import java.time.Duration;
import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ROC-186: {@code rocket.ai.jobs.*} 설정. 기본값은 보관 24시간·최대 2,000건(공통 ADR-043 제안, 임시값)이고, 잘못된 값이면 기동하지 않는다.
 */
class AiJobPropertiesTests {

	@Test
	@DisplayName("ROC-186: application.properties 기본값은 보관 24시간·최대 2,000건이다")
	void applicationPropertiesDefaults() throws Exception {
		AiJobProperties properties = bind(Map.of());

		assertThat(properties.ttl()).isEqualTo(Duration.ofHours(24));
		assertThat(properties.maxEntries()).isEqualTo(2000);
	}

	@Test
	@DisplayName("ROC-186: 설정으로 보관 기간과 최대 수를 바꿀 수 있다")
	void canBeOverridden() throws Exception {
		AiJobProperties properties = bind(Map.of("rocket.ai.jobs.ttl", "6h", "rocket.ai.jobs.max-entries", "50"));

		assertThat(properties.ttl()).isEqualTo(Duration.ofHours(6));
		assertThat(properties.maxEntries()).isEqualTo(50);
	}

	@Test
	@DisplayName("ROC-186: 보관 기간이 0 이하이거나 최대 수가 1보다 작으면 기동하지 않는다")
	void rejectsInvalidValues() {
		assertThatThrownBy(() -> new AiJobProperties(Duration.ZERO, 10)).isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("rocket.ai.jobs.ttl");
		assertThatThrownBy(() -> new AiJobProperties(Duration.ofHours(-1), 10))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("rocket.ai.jobs.ttl");
		assertThatThrownBy(() -> new AiJobProperties(Duration.ofHours(1), 0))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("rocket.ai.jobs.max-entries");
	}

	private static AiJobProperties bind(Map<String, Object> overrides) throws Exception {
		Properties loaded = PropertiesLoaderUtils.loadAllProperties("application.properties");
		MutablePropertySources sources = new MutablePropertySources();
		sources.addLast(new MapPropertySource("overrides", overrides));
		sources.addLast(new PropertiesPropertySource("application", loaded));
		Binder binder = new Binder(ConfigurationPropertySources.from(sources),
				new PropertySourcesPlaceholdersResolver(sources));
		return binder.bindOrCreate("rocket.ai.jobs", AiJobProperties.class);
	}

}
