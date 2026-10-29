package com.naeilmarket.rocket.consumer.oauth;

import com.naeilmarket.rocket.consumer.entity.OAuthProvider;

/**
 * 제공자가 사용자가 보낸 값(인가 코드, 또는 인가 요청과 다른 redirectUri)을 거부했다. 사용자가 소셜 로그인을 다시 하면
 * 해결되므로 400 {@code INVALID_INPUT}으로 응답한다.
 *
 * <p>메시지에는 걸러 낸 제공자 오류 코드(예: {@code invalid_grant})만 넣는다. 제공자의 오류 설명에는 인가 코드 원문이 들어갈 수
 * 있어(카카오 KOE320) 넣지 않는다.
 */
public class InvalidAuthorizationCodeException extends RuntimeException {

	/** 인가 코드가 잘못됐거나 만료·이미 사용됨. */
	public static final String FIELD_CODE = "code";

	/** redirectUri가 인가 요청에 쓴 값과 다름. */
	public static final String FIELD_REDIRECT_URI = "redirectUri";

	private final String field;

	private final boolean possibleMisconfiguration;

	/**
	 * @param providerError 로그에 남길 수 있게 걸러 낸 제공자 오류 코드
	 * @param field 응답 {@code details.fields}에 알려 줄 입력 항목
	 * @param possibleMisconfiguration 서버 키 설정 오류일 수도 있는 오류 코드면 {@code true}(WARN 로그)
	 */
	public InvalidAuthorizationCodeException(OAuthProvider provider, String providerError, String field,
			boolean possibleMisconfiguration) {
		super(provider.code() + " rejected the authorization request: " + providerError);
		this.field = field;
		this.possibleMisconfiguration = possibleMisconfiguration;
	}

	public String getField() {
		return this.field;
	}

	public boolean isPossibleMisconfiguration() {
		return this.possibleMisconfiguration;
	}

}
