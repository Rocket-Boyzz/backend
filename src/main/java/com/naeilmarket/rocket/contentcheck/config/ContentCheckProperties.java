package com.naeilmarket.rocket.contentcheck.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 문구 검사 설정({@code rocket.content-check.*}).
 *
 * @param bannedTermsLocation 금지어 목록 파일 위치(Spring 리소스 경로, 예: {@code classpath:...}, {@code file:...}). 비어
 * 있으면 기본 목록
 */
@ConfigurationProperties(prefix = "rocket.content-check")
public record ContentCheckProperties(String bannedTermsLocation) {

	public static final String DEFAULT_BANNED_TERMS_LOCATION = "classpath:content-check/banned-terms.txt";

	public ContentCheckProperties {
		if (bannedTermsLocation == null || bannedTermsLocation.isBlank()) {
			bannedTermsLocation = DEFAULT_BANNED_TERMS_LOCATION;
		}
	}

}
