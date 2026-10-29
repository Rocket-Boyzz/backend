package com.naeilmarket.rocket.consumer.oauth;

import java.net.URI;
import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 소비자 소셜 로그인 설정({@code rocket.oauth.*}, ADR 2026-10-29-oauth-social-login).
 *
 * <p>client-id·client-secret은 환경변수로만 받는다(ADR-018). 값이 비어 있는 제공자는 쓰지 않는 제공자로 보고
 * 그 제공자로 온 요청은 400 {@code UNSUPPORTED_PROVIDER}로 거부한다. 그래서 키가 없어도 애플리케이션은 기동한다.
 *
 * @param connectTimeout 제공자 연결 제한 시간
 * @param readTimeout 제공자 응답 읽기 제한 시간
 * @param allowedRedirectUris 프론트가 보낼 수 있는 redirectUri 목록. 정확히 같은 문자열만 허용한다
 * @param kakao 카카오 설정
 * @param naver 네이버 설정
 * @param google Google 설정
 */
@ConfigurationProperties(prefix = "rocket.oauth")
public record OAuthProperties(Duration connectTimeout, Duration readTimeout, List<String> allowedRedirectUris,
		Provider kakao, Provider naver, Provider google) {

	public OAuthProperties {
		requirePositive(connectTimeout, "rocket.oauth.connect-timeout");
		requirePositive(readTimeout, "rocket.oauth.read-timeout");
		allowedRedirectUris = (allowedRedirectUris != null)
				? allowedRedirectUris.stream().filter((uri) -> uri != null && !uri.isBlank()).map(String::strip).toList()
				: List.of();
	}

	private static void requirePositive(Duration duration, String name) {
		if (duration == null || duration.isZero() || duration.isNegative()) {
			throw new IllegalStateException(name + " must be a positive duration");
		}
	}

	/**
	 * 제공자 하나의 설정.
	 * @param clientId 제공자 콘솔에서 받은 클라이언트 ID(카카오는 REST API 키)
	 * @param clientSecret 제공자 콘솔에서 받은 클라이언트 시크릿. 서버에만 둔다
	 * @param tokenUri 인가 코드를 토큰으로 바꾸는 엔드포인트
	 * @param userInfoUri 고유 ID를 조회하는 사용자 정보 엔드포인트
	 */
	public record Provider(String clientId, String clientSecret, URI tokenUri, URI userInfoUri) {

		/**
		 * 키와 엔드포인트가 모두 있으면 {@code true}.
		 */
		public boolean isConfigured() {
			return !isBlank(this.clientId) && !isBlank(this.clientSecret) && this.tokenUri != null
					&& this.userInfoUri != null;
		}

		private static boolean isBlank(String value) {
			return value == null || value.isBlank();
		}

		// 설정 객체가 로그·오류 보고서에 찍혀도 클라이언트 시크릿이 남지 않게 한다.
		@Override
		public String toString() {
			return "Provider[configured=" + isConfigured() + ", tokenUri=" + this.tokenUri + ", userInfoUri="
					+ this.userInfoUri + "]";
		}

	}

}
