package com.naeilmarket.rocket.consumer.service;

import java.net.URI;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.consumer.entity.OAuthProvider;
import com.naeilmarket.rocket.consumer.oauth.OAuthProperties;
import com.naeilmarket.rocket.consumer.oauth.OAuthProviderClients;
import com.naeilmarket.rocket.consumer.persistence.ConsumerRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 키 설정에 따른 제공자 선택을 DB·네트워크 없이 확인한다. 키가 없는 제공자는 쓰지 않는 제공자와 같다.
 */
class ConsumerOAuthLoginServiceTests {

	private static final String REDIRECT_URI = "http://localhost:5173/oauth/callback";

	private final ConsumerRepository consumers = mock(ConsumerRepository.class);

	private final JwtTokenService tokens = mock(JwtTokenService.class);

	@ParameterizedTest
	@ValueSource(strings = { "naver", "google" })
	@DisplayName("client-id·client-secret이 비어 있는 제공자는 400 UNSUPPORTED_PROVIDER이고 입력 확인보다 먼저다")
	void unconfiguredProviderIsUnsupported(String provider) {
		ConsumerOAuthLoginService service = service(onlyKakaoConfigured());

		assertThatThrownBy(() -> service.login(provider, null, null, null)).isInstanceOf(BusinessException.class)
			.extracting((ex) -> ((BusinessException) ex).getErrorCode())
			.isEqualTo(ErrorCode.UNSUPPORTED_PROVIDER);
		verifyNoInteractions(this.consumers, this.tokens);
	}

	@Test
	@DisplayName("키가 있는 제공자만 클라이언트를 만든다")
	void onlyConfiguredProvidersHaveClients() {
		OAuthProviderClients clients = new OAuthProviderClients(onlyKakaoConfigured());

		assertThat(clients.configured(OAuthProvider.KAKAO)).isPresent();
		assertThat(clients.configured(OAuthProvider.NAVER)).isEmpty();
		assertThat(clients.configured(OAuthProvider.GOOGLE)).isEmpty();
	}

	@Test
	@DisplayName("허용 redirectUri 목록이 비어 있으면 어떤 주소도 허용하지 않는다")
	void emptyAllowListRejectsEverything() {
		OAuthProviderClients clients = new OAuthProviderClients(properties(List.of(" ", ""), configured()));

		assertThat(clients.isAllowedRedirectUri(REDIRECT_URI)).isFalse();
		assertThat(clients.isAllowedRedirectUri("")).isFalse();
		assertThat(clients.isAllowedRedirectUri(null)).isFalse();
	}

	@Test
	@DisplayName("설정 객체를 문자열로 바꿔도 클라이언트 시크릿이 나오지 않는다")
	void propertiesDoNotPrintSecrets() {
		assertThat(onlyKakaoConfigured().toString()).doesNotContain("kakao-secret").doesNotContain("kakao-id");
	}

	private ConsumerOAuthLoginService service(OAuthProperties properties) {
		return new ConsumerOAuthLoginService(new OAuthProviderClients(properties), this.consumers, this.tokens);
	}

	private static OAuthProperties onlyKakaoConfigured() {
		return new OAuthProperties(Duration.ofSeconds(3), Duration.ofSeconds(5), List.of(REDIRECT_URI), configured(),
				new OAuthProperties.Provider("", "", URI.create("https://nid.example/token"),
						URI.create("https://nid.example/me")),
				new OAuthProperties.Provider("google-id", " ", URI.create("https://google.example/token"),
						URI.create("https://google.example/userinfo")));
	}

	private static OAuthProperties properties(List<String> allowed, OAuthProperties.Provider kakao) {
		return new OAuthProperties(Duration.ofSeconds(3), Duration.ofSeconds(5), allowed, kakao, null,
				null);
	}

	private static OAuthProperties.Provider configured() {
		return new OAuthProperties.Provider("kakao-id", "kakao-secret", URI.create("https://kakao.example/token"),
				URI.create("https://kakao.example/me"));
	}

}
