package com.naeilmarket.rocket.company.service;

import java.util.regex.Pattern;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.persistence.UniqueConstraints;
import com.naeilmarket.rocket.common.security.PasswordHasher;
import com.naeilmarket.rocket.company.entity.BizRegNo;
import com.naeilmarket.rocket.company.entity.Company;
import com.naeilmarket.rocket.company.persistence.CompanyRepository;

/**
 * 기업 가입(API 명세서 §4 POST /companies). 입력 항목마다 명세서 오류 표의 코드로 거부하고,
 * 비밀번호는 scrypt 해시로만 저장한다. 오류 메시지·details에 비밀번호·사업자등록번호 원문을 넣지 않는다.
 *
 * <p>순서: 입력 검증 → 중복 사전 확인 → 해시 계산(트랜잭션 밖) → 짧은 트랜잭션으로 저장.
 * scrypt 계산·대기 동안 DB 커넥션을 잡지 않도록 이 메서드 전체를 트랜잭션으로 묶지 않는다.
 */
@Service
public class CompanySignupService {

	static final String LOGIN_ID_UNIQUE_CONSTRAINT = "company_loginId_key";

	static final String BIZ_REG_NO_UNIQUE_CONSTRAINT = "company_bizRegNo_key";

	// 영문 소문자·숫자·밑줄 4~20자
	private static final Pattern LOGIN_ID = Pattern.compile("^[a-z0-9_]{4,20}$");

	// PoC 기준 8자 이상
	private static final int PASSWORD_MIN_LENGTH = 8;

	private final CompanyRepository companies;

	private final PasswordHasher passwordHasher;

	public CompanySignupService(CompanyRepository companies, PasswordHasher passwordHasher) {
		this.companies = companies;
		this.passwordHasher = passwordHasher;
	}

	/**
	 * 가입 1단계 사업자등록번호 확인(API 명세서 §4 {@code POST /companies/bizno-check}, ROC-108). 가입과 같은 순서·같은 코드로
	 * 회사명 → 형식·검증 숫자 → 중복을 본다. 계정은 만들지 않으며, 가입할 때 다시 확인한다.
	 * @return 하이픈을 뺀 숫자 10자리
	 */
	public String checkBizRegNo(String name, String bizRegNo) {
		String digits = validateNameAndBizRegNo(name, bizRegNo);
		if (this.companies.existsByBizRegNo(digits)) {
			throw new BusinessException(ErrorCode.BIZ_REG_NO_TAKEN);
		}
		return digits;
	}

	public Company signUp(String name, String bizRegNo, String loginId, String password, String passwordConfirm) {
		String digits = validateNameAndBizRegNo(name, bizRegNo);
		if (loginId == null || !LOGIN_ID.matcher(loginId).matches()) {
			throw new BusinessException(ErrorCode.INVALID_LOGIN_ID);
		}
		if (password == null || password.codePointCount(0, password.length()) < PASSWORD_MIN_LENGTH) {
			throw new BusinessException(ErrorCode.PASSWORD_TOO_SHORT);
		}
		if (!password.equals(passwordConfirm)) {
			throw new BusinessException(ErrorCode.PASSWORD_MISMATCH);
		}

		// 해시 계산(scrypt) 전에 중복을 먼저 확인한다.
		if (this.companies.existsByLoginId(loginId)) {
			throw new BusinessException(ErrorCode.LOGIN_ID_TAKEN);
		}
		if (this.companies.existsByBizRegNo(digits)) {
			throw new BusinessException(ErrorCode.BIZ_REG_NO_TAKEN);
		}

		String passwordHash = this.passwordHasher.encode(password);
		Company company = new Company(name.strip(), digits, loginId, passwordHash);
		// 저장은 리포지토리 saveAndFlush 자체 트랜잭션(insert 한 번)으로 끝낸다.
		// 위 확인 뒤 동시에 들어온 가입은 UNIQUE 제약에 걸린다. 같은 오류 코드로 바꾸고, 제약 위반 예외는
		// 사업자등록번호 원문을 담고 있을 수 있어 원인으로 넘기지 않는다.
		try {
			return this.companies.saveAndFlush(company);
		}
		catch (DataIntegrityViolationException ex) {
			if (UniqueConstraints.isViolated(ex, LOGIN_ID_UNIQUE_CONSTRAINT)) {
				throw new BusinessException(ErrorCode.LOGIN_ID_TAKEN);
			}
			if (UniqueConstraints.isViolated(ex, BIZ_REG_NO_UNIQUE_CONSTRAINT)) {
				throw new BusinessException(ErrorCode.BIZ_REG_NO_TAKEN);
			}
			throw ex;
		}
	}

	// 가입과 가입 1단계 확인이 같은 순서로 검사한다: 회사명 → 사업자등록번호 형식·검증 숫자.
	private static String validateNameAndBizRegNo(String name, String bizRegNo) {
		if (name == null || name.isBlank()) {
			throw new BusinessException(ErrorCode.COMPANY_NAME_REQUIRED);
		}
		return BizRegNo.normalize(bizRegNo).orElseThrow(() -> new BusinessException(ErrorCode.INVALID_BIZ_REG_NO));
	}

}
