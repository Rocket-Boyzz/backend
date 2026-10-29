package com.naeilmarket.rocket.common.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * JWT_SECRET이 없거나 32바이트보다 짧으면 애플리케이션이 기동하지 않는지 확인한다.
 */
class JwtPropertiesTests {

	private static final String VALID_SECRET = "0123456789abcdef0123456789abcdef";

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withUserConfiguration(PropertiesConfig.class)
		.withPropertyValues("rocket.jwt.access-ttl=30m", "rocket.jwt.refresh-ttl=14d", "rocket.jwt.signup-ttl=10m");

	@Test
	@DisplayName("32바이트 서명 키와 설정한 유효 시간으로 기동한다")
	void startsWith32ByteSecret() {
		this.runner.withPropertyValues("rocket.jwt.secret=" + VALID_SECRET).run((context) -> {
			assertThat(context).hasNotFailed();
			JwtProperties properties = context.getBean(JwtProperties.class);
			assertThat(properties.accessTtl()).hasMinutes(30);
			assertThat(properties.refreshTtl()).hasDays(14);
			assertThat(properties.signupTtl()).hasMinutes(10);
			assertThat(properties.toString()).doesNotContain(VALID_SECRET);
		});
	}

	@Test
	@DisplayName("서명 키가 32바이트보다 짧으면 기동하지 않고, 오류 메시지에 키 값이 없다")
	void failsWithShortSecret() {
		String shortSecret = VALID_SECRET.substring(1);
		this.runner.withPropertyValues("rocket.jwt.secret=" + shortSecret).run((context) -> {
			assertThat(context).hasFailed();
			assertThat(context.getStartupFailure()).rootCause()
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("at least 32 bytes")
				.hasMessageNotContaining(shortSecret);
		});
	}

	@Test
	@DisplayName("서명 키가 없거나 비어 있으면 기동하지 않는다")
	void failsWithoutSecret() {
		this.runner.run((context) -> assertThat(context).hasFailed());
		this.runner.withPropertyValues("rocket.jwt.secret=").run((context) -> assertThat(context).hasFailed());
	}

	@Test
	@DisplayName("유효 시간이 0이면 기동하지 않는다")
	void failsWithZeroTtl() {
		this.runner.withPropertyValues("rocket.jwt.secret=" + VALID_SECRET, "rocket.jwt.access-ttl=0s")
			.run((context) -> assertThat(context).hasFailed());
	}

	@Configuration(proxyBeanMethods = false)
	@EnableConfigurationProperties(JwtProperties.class)
	static class PropertiesConfig {

	}

}
