package com.naeilmarket.rocket.consumer.dto;

import java.util.UUID;

import com.naeilmarket.rocket.common.security.AuthTokenIssuer;
import com.naeilmarket.rocket.consumer.entity.Consumer;

/**
 * 가입 완료. 내 계정 응답에 로그인 토큰을 더했다. refreshToken은 쿠키로 준다.
 */
public record SignupCompleteResponse(UUID id, String nickname, String ageGroup, String gender,
		boolean profileComplete, String accessToken, String tokenType) {

	public static SignupCompleteResponse from(Consumer consumer, String accessToken) {
		return new SignupCompleteResponse(consumer.getId(), consumer.getNickname(),
				consumer.getAgeGroup().label(), consumer.getGender().label(), true, accessToken,
				AuthTokenIssuer.TOKEN_TYPE);
	}

	// 응답 객체가 로그에 찍혀도(Spring Web DEBUG·TRACE의 응답 본문) 토큰 원문이 남지 않게 한다(ROC-106).
	@Override
	public String toString() {
		return "SignupCompleteResponse[id=" + this.id + ", nickname=" + this.nickname + ", ageGroup=" + this.ageGroup
				+ ", gender=" + this.gender + ", profileComplete=" + this.profileComplete
				+ ", accessToken=***, tokenType=" + this.tokenType + "]";
	}

}
