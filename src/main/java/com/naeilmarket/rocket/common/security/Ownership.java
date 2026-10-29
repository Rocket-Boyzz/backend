package com.naeilmarket.rocket.common.security;

import java.util.UUID;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;

/**
 * 토큰의 계정으로 자원의 소유자를 확인한다(ADR-009, API 명세서 §13, NFR-006, AC-10,
 * ADR 2026-10-29-role-access-rules).
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>소유자는 {@link AuthenticatedAccount}(accessToken의 {@code sub}·{@code role})로만 정한다. URL 경로·쿼리·요청 본문에
 * 들어 있는 {@code companyId}·{@code consumerId}는 믿지 않고 소유 확인에 쓰지 않는다. URL의 자원 ID(productId 등)로
 * DB에서 자원을 읽은 뒤, 그 자원에 저장된 실제 소유자 값(예: {@code product.companyId})을 넘긴다.</li>
 * <li><b>소유 확인은 자원 데이터를 응답에 싣기 전에 한다.</b> AI 서버 호출·쓰기 같은 부수 효과보다도 먼저 한다.
 * 응답 DTO를 만든 뒤 확인하거나, 오류 메시지·details에 자원의 값을 넣으면 다른 기업의 데이터가 새어 나간다
 * (BR-006, AC-10 "기업 B의 데이터가 반환되지 않는다").</li>
 * <li>목록 조회는 이 메서드로 하나씩 거르지 말고, 토큰의 계정 ID를 조회 조건으로 쓴다
 * (예: {@code findByCompanyId(Ownership.requireCompany(account))}).</li>
 * <li>경로별 역할 규칙({@code RoleAccessRules})이 먼저 역할을 거른다. 여기의 역할 확인은 규칙이 빠졌을 때를 대비한 이중
 * 확인이라 공통 {@code FORBIDDEN}을 쓴다. 소유자가 다를 때만 기능별 코드를 쓴다.</li>
 * </ul>
 */
public final class Ownership {

	private Ownership() {
	}

	/**
	 * 기업 계정이면 그 기업 ID(= 기업 계정 ID)를 돌려준다.
	 * @throws BusinessException 로그인하지 않았으면 401 {@code UNAUTHORIZED}, 기업 계정이 아니면 403 {@code FORBIDDEN}
	 */
	public static UUID requireCompany(AuthenticatedAccount account) {
		return requireRole(account, AccountRole.COMPANY);
	}

	/**
	 * 자원의 소유 기업이 토큰의 기업과 같은지 확인한다. 등록 건·상품·대시보드 지표·AI 인사이트·AI 작업에 쓴다.
	 * @param resourceCompanyId DB에서 읽은 자원의 소유 기업 ID. URL·본문의 값을 넘기지 않는다. {@code null}이면 거부한다.
	 * @return 토큰의 기업 ID
	 * @throws BusinessException 기업 계정이 아니면 403 {@code FORBIDDEN}, 다른 기업의 자원이면 403
	 * {@code FORBIDDEN_COMPANY}
	 */
	public static UUID requireOwnedBy(AuthenticatedAccount account, UUID resourceCompanyId) {
		UUID companyId = requireCompany(account);
		if (!companyId.equals(resourceCompanyId)) {
			throw new BusinessException(ErrorCode.FORBIDDEN_COMPANY);
		}
		return companyId;
	}

	/**
	 * {@link #requireOwnedBy}가 통과시키는 경우인지 예외 없이 판정한다. 응답 없이 조건부로 부수 효과를 낼지만 정할 때 쓴다(예: 진열 요청
	 * 첫 단계의 문구 검사). 오류 응답은 이어서 {@link #requireOwnedBy}로 낸다.
	 * @param resourceCompanyId DB에서 읽은 자원의 소유 기업 ID. {@code null}이면 {@code false}
	 */
	public static boolean isOwnedBy(AuthenticatedAccount account, UUID resourceCompanyId) {
		return account != null && account.role() == AccountRole.COMPANY && account.id().equals(resourceCompanyId);
	}

	/**
	 * 소비자 계정이면 그 소비자 ID를 돌려준다.
	 * @throws BusinessException 로그인하지 않았으면 401 {@code UNAUTHORIZED}, 소비자 계정이 아니면 403 {@code FORBIDDEN}
	 */
	public static UUID requireConsumer(AuthenticatedAccount account) {
		return requireRole(account, AccountRole.CONSUMER);
	}

	/**
	 * 가상 주문이 토큰의 소비자 것인지 확인한다(NFR-006 "소비자는 자신의 구매 내역만 조회한다").
	 * @param orderConsumerId DB에서 읽은 주문의 소비자 ID. URL·본문의 값을 넘기지 않는다. {@code null}이면 거부한다.
	 * @return 토큰의 소비자 ID
	 * @throws BusinessException 소비자 계정이 아니면 403 {@code FORBIDDEN}, 다른 소비자의 주문이면 403
	 * {@code FORBIDDEN_ORDER}
	 */
	public static UUID requireOrderOwner(AuthenticatedAccount account, UUID orderConsumerId) {
		UUID consumerId = requireConsumer(account);
		if (!consumerId.equals(orderConsumerId)) {
			throw new BusinessException(ErrorCode.FORBIDDEN_ORDER);
		}
		return consumerId;
	}

	/**
	 * 운영자 계정이면 그 운영자 ID를 돌려준다. 심사 결과에 심사한 운영자로 남긴다.
	 * @throws BusinessException 로그인하지 않았으면 401 {@code UNAUTHORIZED}, 운영자 계정이 아니면 403 {@code FORBIDDEN}
	 */
	public static UUID requireOperator(AuthenticatedAccount account) {
		return requireRole(account, AccountRole.OPERATOR);
	}

	private static UUID requireRole(AuthenticatedAccount account, AccountRole role) {
		if (account == null) {
			throw new BusinessException(ErrorCode.UNAUTHORIZED);
		}
		if (account.role() != role) {
			throw new BusinessException(ErrorCode.FORBIDDEN);
		}
		return account.id();
	}

}
