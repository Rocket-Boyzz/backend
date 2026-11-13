package com.naeilmarket.rocket.common.web;

import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.naeilmarket.rocket.auth.dto.AccessTokenResponse;
import com.naeilmarket.rocket.company.dto.CompanyAuthResponse;
import com.naeilmarket.rocket.company.dto.CompanySummary;
import com.naeilmarket.rocket.consumer.dto.ConsumerSummary;
import com.naeilmarket.rocket.consumer.dto.ExistingConsumerLoginResponse;
import com.naeilmarket.rocket.consumer.dto.NewConsumerLoginResponse;
import com.naeilmarket.rocket.consumer.dto.SignupCompleteResponse;
import com.naeilmarket.rocket.operator.dto.OperatorLoginResponse;
import com.naeilmarket.rocket.operator.dto.OperatorSummary;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-106 토큰이 든 응답 DTO의 toString에 토큰 원문이 없다. Spring Web DEBUG·TRACE는 응답 본문 객체를 toString으로 찍는다
 * ({@code Writing [...]}). 로그에서 어떤 응답인지 알 수 있게 토큰 밖의 필드는 그대로 둔다.
 */
class TokenResponseToStringTests {

	private static final String TOKEN = "eyJhbGciOiJIUzI1NiJ9.payload-part.signature-part";

	private static final UUID ID = UUID.randomUUID();

	@Test
	@DisplayName("ROC-106 기업 가입·로그인 응답은 accessToken을 가린다")
	void companyAuthResponse() {
		String text = new CompanyAuthResponse(TOKEN, "Bearer", new CompanySummary(ID, "가온식품", "123-45-*****"))
			.toString();

		assertMasked(text, "CompanyAuthResponse[");
		assertThat(text).contains("가온식품").contains("123-45-*****");
	}

	@Test
	@DisplayName("ROC-106 운영자 로그인 응답은 accessToken을 가린다")
	void operatorLoginResponse() {
		String text = new OperatorLoginResponse(TOKEN, "Bearer", new OperatorSummary(ID, "op_admin")).toString();

		assertMasked(text, "OperatorLoginResponse[");
		assertThat(text).contains("op_admin");
	}

	@Test
	@DisplayName("ROC-106 토큰 갱신 응답은 accessToken을 가린다")
	void accessTokenResponse() {
		assertMasked(new AccessTokenResponse(TOKEN, "Bearer").toString(), "AccessTokenResponse[");
	}

	@Test
	@DisplayName("ROC-106 소셜 로그인 응답은 accessToken·signupToken을 가린다")
	void consumerLoginResponses() {
		String existing = new ExistingConsumerLoginResponse(TOKEN, "Bearer",
				new ConsumerSummary(ID, "장보기왕", "30대", "여"), false, true)
			.toString();
		String signup = new NewConsumerLoginResponse(TOKEN, true, false).toString();

		assertMasked(existing, "ExistingConsumerLoginResponse[");
		assertThat(existing).contains("장보기왕");
		assertMasked(signup, "NewConsumerLoginResponse[");
	}

	@Test
	@DisplayName("ROC-106 소비자 가입 완료 응답은 accessToken을 가린다")
	void signupCompleteResponse() {
		String text = new SignupCompleteResponse(ID, "장보기왕", "30대", "여", true, TOKEN, "Bearer").toString();

		assertMasked(text, "SignupCompleteResponse[");
		assertThat(text).contains("장보기왕");
	}

	private static void assertMasked(String text, String prefix) {
		assertThat(text).startsWith(prefix)
			.contains("***")
			.doesNotContain(TOKEN)
			.doesNotContain("payload-part")
			.doesNotContain("signature-part");
	}

}
