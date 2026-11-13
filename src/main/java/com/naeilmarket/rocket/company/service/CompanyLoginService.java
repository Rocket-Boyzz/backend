package com.naeilmarket.rocket.company.service;

import java.time.Instant;
import java.util.Optional;

import org.springframework.stereotype.Service;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.PasswordHasher;
import com.naeilmarket.rocket.company.entity.Company;
import com.naeilmarket.rocket.company.persistence.CompanyRepository;

/**
 * 기업 로그인(API 명세서 §4 POST /companies/login). 아이디·비밀번호로만 로그인하고 사업자등록번호는 쓰지 않는다(ADR-009).
 *
 * <ul>
 * <li>아이디가 없어도 더미 해시와 비교해 응답 시간으로 아이디 존재가 드러나지 않게 한다.</li>
 * <li>비밀번호가 맞을 때만 정지 여부를 본다. 틀리면 정지 여부와 관계없이 {@code INVALID_CREDENTIALS}다.</li>
 * <li>해시 비교는 트랜잭션 밖에서 하고, 성공하면 짧은 트랜잭션으로 {@code lastLoginAt}만 갱신한다.</li>
 * </ul>
 */
@Service
public class CompanyLoginService {

	private final CompanyRepository companies;

	private final PasswordHasher passwordHasher;

	public CompanyLoginService(CompanyRepository companies, PasswordHasher passwordHasher) {
		this.companies = companies;
		this.passwordHasher = passwordHasher;
	}

	/**
	 * 로그인에 성공한 기업을 돌려준다.
	 * @throws BusinessException 아이디·비밀번호가 맞지 않으면 {@code INVALID_CREDENTIALS}, 정지된 기업이면
	 * {@code ACCOUNT_SUSPENDED}
	 */
	public Company login(String loginId, String password) {
		// 빈 입력은 아이디 존재와 관계없는 거부라 해시를 계산하지 않는다.
		if (loginId == null || loginId.isBlank() || password == null || password.isEmpty()) {
			throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
		}
		Optional<Company> found = this.companies.findByLoginId(loginId);
		boolean matched = this.passwordHasher.matchesOrDummy(password,
				found.map(Company::getPasswordHash).orElse(null));
		if (!matched || found.isEmpty()) {
			throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
		}
		Company company = found.get();
		if (company.isSuspended()) {
			throw new BusinessException(ErrorCode.ACCOUNT_SUSPENDED);
		}
		this.companies.updateLastLoginAt(company.getId(), Instant.now());
		return company;
	}

}
