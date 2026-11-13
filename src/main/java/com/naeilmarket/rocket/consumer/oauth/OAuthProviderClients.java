package com.naeilmarket.rocket.consumer.oauth;

import java.net.http.HttpClient;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.naeilmarket.rocket.consumer.entity.OAuthProvider;

/**
 * 설정된 제공자 클라이언트 모음. client-id·client-secret·엔드포인트가 모두 있는 제공자만 담는다.
 *
 * <p>제공자 호출은 연결·읽기 제한 시간({@code rocket.oauth.connect-timeout}·{@code read-timeout})을 두고 재시도하지 않는다.
 * 사용자는 소셜 로그인 화면에서 기다리고 있고, 인가 코드는 한 번만 쓸 수 있다.
 */
@Component
@EnableConfigurationProperties(OAuthProperties.class)
public class OAuthProviderClients {

	private final Map<OAuthProvider, OAuthProviderClient> clients = new EnumMap<>(OAuthProvider.class);

	private final OAuthProperties properties;

	public OAuthProviderClients(OAuthProperties properties) {
		this.properties = properties;
		RestClient restClient = restClient(properties);
		register(properties.kakao(), (settings) -> new KakaoOAuthClient(settings, restClient));
		register(properties.naver(), (settings) -> new NaverOAuthClient(settings, restClient));
		register(properties.google(), (settings) -> new GoogleOAuthClient(settings, restClient));
	}

	/**
	 * 설정된 제공자의 클라이언트. 키가 비어 있으면 빈 값이다.
	 */
	public Optional<OAuthProviderClient> configured(OAuthProvider provider) {
		return Optional.ofNullable(this.clients.get(provider));
	}

	/**
	 * 프론트가 보낸 redirectUri가 허용 목록에 정확히 있는지. 목록에 없는 주소로 받은 인가 코드는 토큰으로 바꾸지 않는다
	 * (다른 사이트가 가로챈 코드를 이 서버의 시크릿으로 교환하지 못하게 한다).
	 */
	public boolean isAllowedRedirectUri(String redirectUri) {
		return redirectUri != null && this.properties.allowedRedirectUris().contains(redirectUri);
	}

	private void register(OAuthProperties.Provider settings,
			Function<OAuthProperties.Provider, AbstractOAuthProviderClient> factory) {
		if (settings != null && settings.isConfigured()) {
			OAuthProviderClient client = factory.apply(settings);
			this.clients.put(client.provider(), client);
		}
	}

	/**
	 * JDK HttpClient를 쓴다. HttpURLConnection(SimpleClientHttpRequestFactory)은 스트리밍 모드에서 401 응답의 본문을 읽지 못해
	 * 제공자 오류 코드({@code error})로 분류할 수 없다. 리다이렉트는 따라가지 않는다(제공자 엔드포인트는 바로 응답한다).
	 */
	private static RestClient restClient(OAuthProperties properties) {
		HttpClient httpClient = HttpClient.newBuilder()
			.connectTimeout(properties.connectTimeout())
			.followRedirects(HttpClient.Redirect.NEVER)
			.build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(properties.readTimeout());
		return RestClient.builder().requestFactory(requestFactory).build();
	}

}
