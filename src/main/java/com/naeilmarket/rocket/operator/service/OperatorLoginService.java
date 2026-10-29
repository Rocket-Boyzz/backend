package com.naeilmarket.rocket.operator.service;

import java.time.Instant;
import java.util.Optional;

import org.springframework.stereotype.Service;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.PasswordHasher;
import com.naeilmarket.rocket.operator.entity.Operator;
import com.naeilmarket.rocket.operator.persistence.OperatorRepository;

/**
 * 운영자 로그인(API 명세서 §4 POST /operators/login). 기업 로그인과 같은 규칙이다.
 * 아이디가 없어도 더미 해시와 비교하고, 해시 비교는 트랜잭션 밖에서 한다. 운영자 계정에는 정지 상태가 없다.
 */
@Service
public class OperatorLoginService {

	private final OperatorRepository operators;

	private final PasswordHasher passwordHasher;

	public OperatorLoginService(OperatorRepository operators, PasswordHasher passwordHasher) {
		this.operators = operators;
		this.passwordHasher = passwordHasher;
	}

	/**
	 * 로그인에 성공한 운영자를 돌려준다.
	 * @throws BusinessException 아이디·비밀번호가 맞지 않으면 {@code INVALID_CREDENTIALS}
	 */
	public Operator login(String loginId, String password) {
		// 빈 입력은 아이디 존재와 관계없는 거부라 해시를 계산하지 않는다.
		if (loginId == null || loginId.isBlank() || password == null || password.isEmpty()) {
			throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
		}
		Optional<Operator> found = this.operators.findByLoginId(loginId);
		boolean matched = this.passwordHasher.matchesOrDummy(password,
				found.map(Operator::getPasswordHash).orElse(null));
		if (!matched || found.isEmpty()) {
			throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
		}
		Operator operator = found.get();
		this.operators.updateLastLoginAt(operator.getId(), Instant.now());
		return operator;
	}

}
