package com.naeilmarket.rocket.ai.client;

import java.time.Duration;
import java.util.List;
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
 * ROC-185: {@code rocket.ai.*} 설정 바인딩. AI_BASE_URL·AI_SERVICE_TOKEN을 비워 둔 .env.example 그대로여도 읽히고,
 * 토큰 값이 설정 객체의 문자열 표현이나 오류 메시지에 남지 않는지 확인한다.
 */
class AiPropertiesTests {

	private static final String TOKEN = "service-token-value-1234";

	@Test
	@DisplayName("ROC-185: application.properties 기본값은 주소·토큰이 비어 있고 연결 3초·응답 5초다")
	void applicationPropertiesDefaults() throws Exception {
		AiProperties properties = bindFromApplicationProperties(Map.of());

		assertThat(properties.baseUrl()).isEmpty();
		assertThat(properties.serviceToken()).isEmpty();
		assertThat(properties.connectTimeout()).isEqualTo(Duration.ofSeconds(3));
		assertThat(properties.readTimeout()).isEqualTo(Duration.ofSeconds(5));
		assertThat(properties.isBaseUrlConfigured()).isFalse();
		assertThat(properties.hasServiceToken()).isFalse();
	}

	@Test
	@DisplayName("ROC-185: 환경변수 AI_BASE_URL·AI_SERVICE_TOKEN이 rocket.ai.base-url·service-token으로 들어간다")
	void environmentVariablesFillAddressAndToken() throws Exception {
		AiProperties properties = bindFromApplicationProperties(
				Map.of("AI_BASE_URL", "http://ai.internal:8000", "AI_SERVICE_TOKEN", TOKEN));

		assertThat(properties.baseUrl()).isEqualTo("http://ai.internal:8000");
		assertThat(properties.serviceToken()).isEqualTo(TOKEN);
		assertThat(properties.isBaseUrlConfigured()).isTrue();
		assertThat(properties.hasServiceToken()).isTrue();
	}

	@Test
	@DisplayName("ROC-185: 주소 끝의 /는 지우고 앞뒤 공백은 무시한다")
	void trimsAddress() {
		AiProperties properties = new AiProperties(" http://ai.internal:8000/ ", "", Duration.ofSeconds(3),
				Duration.ofSeconds(5));

		assertThat(properties.baseUrl()).isEqualTo("http://ai.internal:8000");
	}

	@Test
	@DisplayName("ROC-185: 주소가 http(s) 절대 주소가 아니면 기동하지 않는다")
	void rejectsMalformedAddress() {
		assertThatThrownBy(() -> new AiProperties("ai.internal:8000", "", Duration.ofSeconds(3), Duration.ofSeconds(5)))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("rocket.ai.base-url");
		assertThatThrownBy(() -> new AiProperties("ftp://ai.internal", "", Duration.ofSeconds(3), Duration.ofSeconds(5)))
			.isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> new AiProperties("http://ai internal", "", Duration.ofSeconds(3), Duration.ofSeconds(5)))
			.isInstanceOf(IllegalStateException.class);
	}

	@Test
	@DisplayName("ROC-185: 주소가 /ai/v1로 끝나면 기동하지 않고, 메시지에 서버 주소만 쓰라고 안내한다(프록시 접두 경로는 허용)")
	void rejectsAddressEndingWithApiPrefix() {
		for (String url : List.of("http://ai.internal:8000/ai/v1", "http://ai.internal:8000/ai/v1/",
				"http://ai.internal:8000/gateway/ai/v1", "http://ai.internal:8000/AI/V1")) {
			assertThatThrownBy(() -> new AiProperties(url, "", Duration.ofSeconds(3), Duration.ofSeconds(5)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("AI_BASE_URL")
				.hasMessageContaining("/ai/v1")
				.satisfies((ex) -> assertThat(ex.getMessage()).doesNotContain("ai.internal"));
		}

		assertThat(new AiProperties("http://ai.internal:8000/gateway", "", Duration.ofSeconds(3), Duration.ofSeconds(5))
			.baseUrl()).isEqualTo("http://ai.internal:8000/gateway");
		assertThat(new AiProperties("http://ai.internal:8000/ai/v10", "", Duration.ofSeconds(3), Duration.ofSeconds(5))
			.baseUrl()).isEqualTo("http://ai.internal:8000/ai/v10");
	}

	@Test
	@DisplayName("ROC-185: 주소에 userinfo·query·fragment가 있으면 기동하지 않고, 메시지에 주소 원문(자격증명)을 넣지 않는다")
	void rejectsUserInfoQueryAndFragmentWithoutEchoingAddress() {
		for (String url : List.of("http://user:s3cretpw@ai.internal:8000", "http://s3cretpw@ai.internal:8000/gateway",
				"http://ai.internal:8000?key=s3cretpw", "http://ai.internal:8000/gateway?",
				"http://ai.internal:8000#s3cretpw")) {
			assertThatThrownBy(() -> new AiProperties(url, "", Duration.ofSeconds(3), Duration.ofSeconds(5)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("rocket.ai.base-url")
				.satisfies((ex) -> assertThat(ex.getMessage()).doesNotContain("s3cretpw").doesNotContain("ai.internal"));
		}
	}

	@Test
	@DisplayName("ROC-185: 제한 시간이 없거나 0 이하면 기동하지 않는다")
	void rejectsNonPositiveTimeouts() {
		assertThatThrownBy(() -> new AiProperties("", "", Duration.ZERO, Duration.ofSeconds(5)))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("rocket.ai.connect-timeout");
		assertThatThrownBy(() -> new AiProperties("", "", Duration.ofSeconds(3), Duration.ofSeconds(-1)))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("rocket.ai.read-timeout");
	}

	@Test
	@DisplayName("ROC-185: 토큰에 공백·제어 문자가 있으면 기동하지 않고, 오류 메시지에 토큰 값을 넣지 않는다")
	void rejectsUnsafeTokenWithoutEchoingIt() {
		String broken = "abc def\r\nX-Injected: 1";

		assertThatThrownBy(() -> new AiProperties("", broken, Duration.ofSeconds(3), Duration.ofSeconds(5)))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("rocket.ai.service-token")
			.satisfies((ex) -> assertThat(ex.getMessage()).doesNotContain("abc").doesNotContain("Injected"));
	}

	@Test
	@DisplayName("ROC-185: 설정 객체의 문자열 표현에 토큰 값이 없다")
	void toStringDoesNotContainToken() {
		AiProperties properties = new AiProperties("http://ai.internal:8000", TOKEN, Duration.ofSeconds(3),
				Duration.ofSeconds(5));

		assertThat(properties.toString()).doesNotContain(TOKEN).contains("http://ai.internal:8000");
	}

	/**
	 * main의 application.properties를 읽어 {@code ${AI_BASE_URL:}} 같은 자리표시자까지 풀어 바인딩한다.
	 * {@code environment}는 OS 환경변수를 흉내 낸다.
	 */
	private static AiProperties bindFromApplicationProperties(Map<String, Object> environment) throws Exception {
		Properties loaded = PropertiesLoaderUtils.loadAllProperties("application.properties");
		MutablePropertySources sources = new MutablePropertySources();
		sources.addLast(new MapPropertySource("environment", environment));
		sources.addLast(new PropertiesPropertySource("application", loaded));
		Binder binder = new Binder(ConfigurationPropertySources.from(sources),
				new PropertySourcesPlaceholdersResolver(sources));
		return binder.bindOrCreate("rocket.ai", AiProperties.class);
	}

}
