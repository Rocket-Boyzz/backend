package com.naeilmarket.rocket.company;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 기업 계정 API(API 명세서 §4). 가입은 비회원이 부른다.
 */
@RestController
@RequestMapping("/api/v1/companies")
public class CompanyController {

	private final CompanySignupService signupService;

	public CompanyController(CompanySignupService signupService) {
		this.signupService = signupService;
	}

	/**
	 * 기업 계정을 만들고 201을 돌려준다. accessToken·tokenType은 JWT 발급(ROC-109)에서 응답에 추가한다.
	 * 입력 검증은 항목별 오류 코드가 정해져 있어 Bean Validation이 아니라 서비스에서 한다.
	 */
	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public CompanySignupResponse signUp(@RequestBody CompanySignupRequest request) {
		Company company = this.signupService.signUp(request.name(), request.bizRegNo(), request.loginId(),
				request.password(), request.passwordConfirm());
		return new CompanySignupResponse(CompanySummary.from(company));
	}

	public record CompanySignupRequest(String name, String bizRegNo, String loginId, String password,
			String passwordConfirm) {

		// 요청 객체가 로그에 찍혀도 비밀번호·사업자등록번호 원문이 남지 않게 한다(API 명세서 §13).
		@Override
		public String toString() {
			return "CompanySignupRequest[name=" + this.name + ", loginId=" + this.loginId + "]";
		}

	}

	public record CompanySignupResponse(CompanySummary company) {
	}

	public record CompanySummary(UUID id, String name, String maskedBizRegNo) {

		static CompanySummary from(Company company) {
			return new CompanySummary(company.getId(), company.getName(), BizRegNo.mask(company.getBizRegNo()));
		}

	}

}
