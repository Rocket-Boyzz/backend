package com.naeilmarket.rocket.consumer.service;

import java.util.List;
import java.util.Map;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.persistence.UniqueConstraints;
import com.naeilmarket.rocket.consumer.controller.ConsumerController;
import com.naeilmarket.rocket.consumer.entity.AgeGroup;
import com.naeilmarket.rocket.consumer.entity.Consumer;
import com.naeilmarket.rocket.consumer.entity.ConsumerIdentity;
import com.naeilmarket.rocket.consumer.entity.Gender;
import com.naeilmarket.rocket.consumer.entity.OAuthProvider;
import com.naeilmarket.rocket.consumer.persistence.ConsumerIdentityRepository;
import com.naeilmarket.rocket.consumer.persistence.ConsumerRepository;

/**
 * 소셜 로그인으로 처음 온 소비자의 가입. OAuth 확인 뒤 받은 provider·providerUid와 프로필 입력
 * (닉네임·연령대·성별)으로 consumer와 consumerIdentity를 한 트랜잭션에서 만든다. 서버에 임시 저장하지 않는다(ADR-005).
 *
 * <p>HTTP 엔드포인트는 PUT /api/v1/consumers/me/profile(가입용 토큰으로 호출, {@link ConsumerController})이다.
 */
@Service
public class ConsumerSignupService {

	static final String NICKNAME_UNIQUE_CONSTRAINT = "consumer_nickname_key";

	static final String IDENTITY_UNIQUE_CONSTRAINT = "consumerIdentity_provider_providerUid_key";

	/** 같은 로그인 수단으로 다시 가입할 때(409 CONFLICT)의 메시지. 가입 완료 API도 같은 메시지를 쓴다. */
	static final String ALREADY_SIGNED_UP_MESSAGE = "이미 가입된 계정입니다.";

	private final ConsumerRepository consumers;

	private final ConsumerIdentityRepository identities;

	public ConsumerSignupService(ConsumerRepository consumers, ConsumerIdentityRepository identities) {
		this.consumers = consumers;
		this.identities = identities;
	}

	/**
	 * 소비자를 가입시키고 만든 소비자를 돌려준다.
	 * @param provider OAuth 제공자 코드(kakao·naver·google)
	 * @param providerUid 제공자가 준 고유 ID
	 * @param nickname 소비자가 직접 입력한 닉네임
	 * @param ageGroup 연령대 6구간 값(예: "20대", "60세 이상")
	 * @param gender 성별 값("여", "남")
	 * @throws BusinessException 입력이 규칙에 맞지 않거나 이미 쓰는 닉네임·로그인 수단일 때
	 */
	@Transactional
	public Consumer signUp(String provider, String providerUid, String nickname, String ageGroup, String gender) {
		OAuthProvider oauthProvider = OAuthProvider.fromCode(provider)
			.orElseThrow(() -> new BusinessException(ErrorCode.UNSUPPORTED_PROVIDER));
		// providerUid는 서버가 OAuth 확인 뒤 가입용 토큰에 담는 값이라 사용자가 고칠 수 없다.
		// 비었으면 입력 오류가 아니라 서버 내부 오류(500)로 본다. 메시지에 원문 값을 넣지 않는다.
		if (isBlank(providerUid)) {
			throw new IllegalArgumentException("providerUid must not be blank");
		}
		// 연령대·성별을 닉네임보다 먼저 검사해 필수 선택 안내와 수집 목적(집계 단위로만 사용)이 먼저 나가게 한다
		// (FR-001, 03 8장).
		if (isBlank(ageGroup) || isBlank(gender)) {
			throw new BusinessException(ErrorCode.PROFILE_REQUIRED);
		}
		AgeGroup validAgeGroup = AgeGroup.fromLabel(ageGroup)
			.orElseThrow(() -> new BusinessException(ErrorCode.INVALID_PROFILE_VALUE));
		Gender validGender = Gender.fromLabel(gender)
			.orElseThrow(() -> new BusinessException(ErrorCode.INVALID_PROFILE_VALUE));
		if (isBlank(nickname)) {
			throw invalidField("nickname", "닉네임을 입력해 주세요.");
		}
		String trimmedNickname = nickname.strip();

		// 같은 provider + providerUid는 가입이 아니라 기존 계정 로그인 대상이다.
		if (this.identities.existsByProviderAndProviderUid(oauthProvider, providerUid)) {
			throw alreadySignedUp();
		}
		if (this.consumers.existsByNickname(trimmedNickname)) {
			throw new BusinessException(ErrorCode.NICKNAME_TAKEN);
		}

		// 위 확인 뒤 동시에 들어온 가입은 UNIQUE 제약에 걸린다. 같은 오류 코드로 바꾸고 트랜잭션은 롤백한다.
		try {
			Consumer consumer = this.consumers.saveAndFlush(new Consumer(trimmedNickname, validAgeGroup, validGender));
			this.identities.saveAndFlush(new ConsumerIdentity(consumer, oauthProvider, providerUid));
			return consumer;
		}
		catch (DataIntegrityViolationException ex) {
			if (UniqueConstraints.isViolated(ex, NICKNAME_UNIQUE_CONSTRAINT)) {
				throw new BusinessException(ErrorCode.NICKNAME_TAKEN);
			}
			if (UniqueConstraints.isViolated(ex, IDENTITY_UNIQUE_CONSTRAINT)) {
				throw alreadySignedUp();
			}
			throw ex;
		}
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

	private static BusinessException invalidField(String field, String reason) {
		return new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
				Map.of("fields", List.of(Map.of("field", field, "reason", reason))));
	}

	private static BusinessException alreadySignedUp() {
		return new BusinessException(ErrorCode.CONFLICT, ALREADY_SIGNED_UP_MESSAGE, Map.of());
	}

}
