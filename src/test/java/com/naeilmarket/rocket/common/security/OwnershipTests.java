package com.naeilmarket.rocket.common.security;

import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OwnershipTests {

	private static final UUID COMPANY_A = UUID.randomUUID();

	private static final UUID COMPANY_B = UUID.randomUUID();

	private static final UUID CONSUMER_A = UUID.randomUUID();

	private static final UUID CONSUMER_B = UUID.randomUUID();

	@Test
	@DisplayName("기업 계정이면 토큰의 계정 ID를 기업 ID로 돌려준다")
	void requireCompanyReturnsAccountId() {
		assertThat(Ownership.requireCompany(company(COMPANY_A))).isEqualTo(COMPANY_A);
	}

	@ParameterizedTest
	@EnumSource(value = AccountRole.class, names = "COMPANY", mode = EnumSource.Mode.EXCLUDE)
	@DisplayName("기업이 아닌 계정은 403 FORBIDDEN이다")
	void requireCompanyRejectsOtherRoles(AccountRole role) {
		assertCode(() -> Ownership.requireCompany(new AuthenticatedAccount(UUID.randomUUID(), role)),
				ErrorCode.FORBIDDEN);
	}

	@Test
	@DisplayName("로그인하지 않았으면 401 UNAUTHORIZED다")
	void rejectsMissingAccount() {
		assertCode(() -> Ownership.requireCompany(null), ErrorCode.UNAUTHORIZED);
		assertCode(() -> Ownership.requireOwnedBy(null, COMPANY_A), ErrorCode.UNAUTHORIZED);
		assertCode(() -> Ownership.requireConsumer(null), ErrorCode.UNAUTHORIZED);
		assertCode(() -> Ownership.requireOrderOwner(null, CONSUMER_A), ErrorCode.UNAUTHORIZED);
	}

	@Test
	@DisplayName("자사 자원이면 통과하고 기업 ID를 돌려준다")
	void requireOwnedByAcceptsOwnResource() {
		assertThat(Ownership.requireOwnedBy(company(COMPANY_A), COMPANY_A)).isEqualTo(COMPANY_A);
	}

	@Test
	@DisplayName("다른 기업의 자원이면 403 FORBIDDEN_COMPANY다")
	void requireOwnedByRejectsOtherCompany() {
		assertCode(() -> Ownership.requireOwnedBy(company(COMPANY_A), COMPANY_B), ErrorCode.FORBIDDEN_COMPANY);
	}

	@Test
	@DisplayName("소유 기업이 비어 있는 자원은 403 FORBIDDEN_COMPANY다")
	void requireOwnedByRejectsResourceWithoutOwner() {
		assertCode(() -> Ownership.requireOwnedBy(company(COMPANY_A), null), ErrorCode.FORBIDDEN_COMPANY);
	}

	@Test
	@DisplayName("같은 ID라도 기업 계정이 아니면 소유자로 보지 않는다(403 FORBIDDEN)")
	void requireOwnedByRejectsSameIdWithOtherRole() {
		AuthenticatedAccount operator = new AuthenticatedAccount(COMPANY_A, AccountRole.OPERATOR);
		assertCode(() -> Ownership.requireOwnedBy(operator, COMPANY_A), ErrorCode.FORBIDDEN);
	}

	@Test
	@DisplayName("isOwnedBy는 requireOwnedBy가 통과시키는 경우에만 true다")
	void isOwnedByMatchesRequireOwnedBy() {
		assertThat(Ownership.isOwnedBy(company(COMPANY_A), COMPANY_A)).isTrue();
		assertThat(Ownership.isOwnedBy(company(COMPANY_A), COMPANY_B)).isFalse();
		assertThat(Ownership.isOwnedBy(company(COMPANY_A), null)).isFalse();
		assertThat(Ownership.isOwnedBy(new AuthenticatedAccount(COMPANY_A, AccountRole.OPERATOR), COMPANY_A)).isFalse();
		assertThat(Ownership.isOwnedBy(new AuthenticatedAccount(COMPANY_A, AccountRole.CONSUMER), COMPANY_A)).isFalse();
		assertThat(Ownership.isOwnedBy(null, COMPANY_A)).isFalse();
	}

	@Test
	@DisplayName("소비자 계정이면 소비자 ID를 돌려주고, 다른 역할은 403 FORBIDDEN이다")
	void requireConsumer() {
		assertThat(Ownership.requireConsumer(consumer(CONSUMER_A))).isEqualTo(CONSUMER_A);
		assertCode(() -> Ownership.requireConsumer(company(COMPANY_A)), ErrorCode.FORBIDDEN);
	}

	@Test
	@DisplayName("본인 주문이면 통과하고, 다른 소비자의 주문이면 403 FORBIDDEN_ORDER다")
	void requireOrderOwner() {
		assertThat(Ownership.requireOrderOwner(consumer(CONSUMER_A), CONSUMER_A)).isEqualTo(CONSUMER_A);
		assertCode(() -> Ownership.requireOrderOwner(consumer(CONSUMER_A), CONSUMER_B), ErrorCode.FORBIDDEN_ORDER);
		assertCode(() -> Ownership.requireOrderOwner(consumer(CONSUMER_A), null), ErrorCode.FORBIDDEN_ORDER);
	}

	@Test
	@DisplayName("소비자가 아닌 계정의 주문 확인은 403 FORBIDDEN이다")
	void requireOrderOwnerRejectsOtherRoles() {
		AuthenticatedAccount sameIdCompany = new AuthenticatedAccount(CONSUMER_A, AccountRole.COMPANY);
		assertCode(() -> Ownership.requireOrderOwner(sameIdCompany, CONSUMER_A), ErrorCode.FORBIDDEN);
	}

	@Test
	@DisplayName("운영자 계정이면 운영자 ID를 돌려주고, 다른 역할은 403 FORBIDDEN, 로그인하지 않았으면 401 UNAUTHORIZED다")
	void requireOperator() {
		UUID operatorId = UUID.randomUUID();
		assertThat(Ownership.requireOperator(new AuthenticatedAccount(operatorId, AccountRole.OPERATOR)))
			.isEqualTo(operatorId);
		assertCode(() -> Ownership.requireOperator(company(COMPANY_A)), ErrorCode.FORBIDDEN);
		assertCode(() -> Ownership.requireOperator(consumer(CONSUMER_A)), ErrorCode.FORBIDDEN);
		assertCode(() -> Ownership.requireOperator(null), ErrorCode.UNAUTHORIZED);
	}

	private static AuthenticatedAccount company(UUID id) {
		return new AuthenticatedAccount(id, AccountRole.COMPANY);
	}

	private static AuthenticatedAccount consumer(UUID id) {
		return new AuthenticatedAccount(id, AccountRole.CONSUMER);
	}

	private static void assertCode(Runnable call, ErrorCode expected) {
		assertThatThrownBy(call::run).isInstanceOfSatisfying(BusinessException.class,
				(ex) -> assertThat(ex.getErrorCode()).isEqualTo(expected));
	}

}
