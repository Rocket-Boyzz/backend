package com.naeilmarket.rocket.auth.service;

import org.springframework.stereotype.Service;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.company.entity.Company;
import com.naeilmarket.rocket.company.persistence.CompanyRepository;
import com.naeilmarket.rocket.consumer.entity.Consumer;
import com.naeilmarket.rocket.consumer.persistence.ConsumerRepository;
import com.naeilmarket.rocket.operator.persistence.OperatorRepository;

/**
 * refreshToken으로 accessToken만 새로 발급한다(ADR 2026-10-29-jwt-auth). refreshToken은 다시 발급하지 않는다.
 *
 * <p>새로 발급하기 전에 계정 상태를 확인한다. 정지된 기업·탈퇴한 소비자는 403, 계정이 없으면 401이다.
 * 이미 발급된 accessToken은 만료까지 그대로 유효하다(ADR-008). 여기서는 새 발급만 막는다.
 */
@Service
public class TokenRefreshService {

	private final JwtTokenService tokens;

	private final CompanyRepository companies;

	private final ConsumerRepository consumers;

	private final OperatorRepository operators;

	public TokenRefreshService(JwtTokenService tokens, CompanyRepository companies, ConsumerRepository consumers,
			OperatorRepository operators) {
		this.tokens = tokens;
		this.companies = companies;
		this.consumers = consumers;
		this.operators = operators;
	}

	/**
	 * 새 accessToken을 돌려준다.
	 * @param refreshToken 쿠키에서 읽은 값. 없으면 {@code null}
	 * @throws BusinessException 토큰이 없거나 만료·잘못됐거나 계정이 없으면 {@code UNAUTHORIZED}, 정지된 기업이면
	 * {@code ACCOUNT_SUSPENDED}, 탈퇴한 소비자면 {@code ACCOUNT_WITHDRAWN}
	 */
	public String refresh(String refreshToken) {
		AuthenticatedAccount account = this.tokens.verifyRefreshToken(refreshToken)
			.orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
		switch (account.role()) {
			case COMPANY -> {
				Company company = this.companies.findById(account.id()).orElseThrow(TokenRefreshService::unauthorized);
				if (company.isSuspended()) {
					throw new BusinessException(ErrorCode.ACCOUNT_SUSPENDED);
				}
			}
			case CONSUMER -> {
				Consumer consumer = this.consumers.findById(account.id()).orElseThrow(TokenRefreshService::unauthorized);
				if (consumer.isWithdrawn()) {
					throw new BusinessException(ErrorCode.ACCOUNT_WITHDRAWN);
				}
			}
			case OPERATOR -> {
				if (!this.operators.existsById(account.id())) {
					throw unauthorized();
				}
			}
		}
		return this.tokens.issueAccessToken(account.id(), account.role());
	}

	private static BusinessException unauthorized() {
		return new BusinessException(ErrorCode.UNAUTHORIZED);
	}

}
