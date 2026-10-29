package com.naeilmarket.rocket.consumer.service;

import java.util.Map;

import org.springframework.stereotype.Service;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.JwtTokenService.SignupClaims;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.consumer.entity.Consumer;
import com.naeilmarket.rocket.consumer.persistence.ConsumerRepository;

/**
 * 로그인한 소비자 본인 계정(API 명세서 §4 GET /consumers/me, PUT /consumers/me/profile).
 *
 * <p>PUT /consumers/me/profile은 가입 완료 전용이다. 가입용 토큰(signupToken)으로 부르면 계정을 만들고, 이미 가입한 소비자의
 * accessToken으로 부르면 409 {@code CONFLICT}다. 프로필 수정은 문서에 요구가 없어 만들지 않았다
 * (ADR 2026-10-29-oauth-social-login).
 */
@Service
public class ConsumerAccountService {

	private final ConsumerRepository consumers;

	private final ConsumerSignupService signupService;

	public ConsumerAccountService(ConsumerRepository consumers, ConsumerSignupService signupService) {
		this.consumers = consumers;
		this.signupService = signupService;
	}

	/**
	 * 토큰의 소비자 계정. 계정이 없으면 401 {@code UNAUTHORIZED}, 탈퇴했으면 403 {@code ACCOUNT_WITHDRAWN}
	 * (토큰 갱신과 같은 규칙, ADR 2026-10-29-jwt-auth).
	 */
	public Consumer me(AuthenticatedAccount account) {
		Consumer consumer = this.consumers.findById(Ownership.requireConsumer(account))
			.orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
		if (consumer.isWithdrawn()) {
			throw new BusinessException(ErrorCode.ACCOUNT_WITHDRAWN);
		}
		return consumer;
	}

	/**
	 * 가입용 토큰의 provider·providerUid와 입력한 프로필로 가입을 마친다. 오류는 가입 서비스 규칙 그대로다
	 * (ADR 2026-10-29-signup-validation-rules).
	 */
	public Consumer completeSignup(SignupClaims signup, String nickname, String ageGroup, String gender) {
		return this.signupService.signUp(signup.provider(), signup.providerUid(), nickname, ageGroup, gender);
	}

	/**
	 * 이미 가입한 소비자가 가입 완료를 다시 부를 때. 재가입과 같은 409 {@code CONFLICT}다.
	 */
	public BusinessException alreadySignedUp() {
		return new BusinessException(ErrorCode.CONFLICT, ConsumerSignupService.ALREADY_SIGNED_UP_MESSAGE, Map.of());
	}

}
