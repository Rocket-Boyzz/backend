package com.naeilmarket.rocket.worldcup.service;

import java.util.UUID;

import org.springframework.stereotype.Component;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.company.entity.Company;
import com.naeilmarket.rocket.company.persistence.CompanyRepository;

/**
 * 기업 월드컵 API가 모두 거치는 첫 확인(ADR 2026-11-12-company-world-cup-api, 자사 상품 목록 {@code CompanyProductListService}와 같은
 * 순서): 기업 아님 403 {@code FORBIDDEN}(경로 규칙이 먼저 거른다) → 토큰의 기업 계정이 없음 401 {@code UNAUTHORIZED}(토큰 갱신과
 * 같음) → 정지 기업 403 {@code ACCOUNT_SUSPENDED}. 정지 기업의 남은 accessToken은 만료까지 유효하므로 요청마다 기업 상태를 확인한다.
 */
@Component
class ActiveCompanyGuard {

	private final CompanyRepository companies;

	ActiveCompanyGuard(CompanyRepository companies) {
		this.companies = companies;
	}

	/**
	 * @return 토큰의 기업 ID
	 * @throws BusinessException 401 {@code UNAUTHORIZED}, 403 {@code FORBIDDEN}, 403 {@code ACCOUNT_SUSPENDED}
	 */
	UUID requireActive(AuthenticatedAccount account) {
		UUID companyId = Ownership.requireCompany(account);
		Company company = this.companies.findById(companyId)
			.orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
		if (company.isSuspended()) {
			throw new BusinessException(ErrorCode.ACCOUNT_SUSPENDED);
		}
		return companyId;
	}

}
