package com.naeilmarket.rocket.product.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.company.entity.Company;
import com.naeilmarket.rocket.company.persistence.CompanyRepository;
import com.naeilmarket.rocket.product.dto.CompanyProductListItem;
import com.naeilmarket.rocket.product.persistence.CompanyProductListQuery;
import com.naeilmarket.rocket.shopping.persistence.ShoppingProductCursor;

/**
 * 기업의 자사 상품 목록(API 명세서 §7, FR-048, ADR 2026-11-04-company-product-list). 진열 중·내린 상품이 한 목록에 섞여 나온다.
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>소유 범위는 토큰의 기업 ID로만 정한다(URL·쿼리에 기업 ID를 받지 않는다). 다른 기업의 상품과 기업과 연결되지 않은 기존 상품은 조회
 * 조건에서 빠진다.</li>
 * <li>확인 순서: 기업 아님 403 {@code FORBIDDEN}(경로 규칙이 먼저 거른다) → 기업 계정 없음 401 {@code UNAUTHORIZED}(토큰 갱신과
 * 같음) → 정지 기업 403 {@code ACCOUNT_SUSPENDED} → 입력 오류 400 {@code INVALID_INPUT}.</li>
 * <li>정렬은 {@code listedAt} 내림차순, 같으면 {@code id} 내림차순이다(장보기 목록과 같음). 커서는 장보기 목록의
 * {@link ShoppingProductCursor}를 그대로 쓴다(같은 키 (listedAt, id)).</li>
 * </ul>
 */
@Service
public class CompanyProductListService {

	static final int DEFAULT_PAGE_SIZE = 20;

	static final int MAX_PAGE_SIZE = 100;

	private final CompanyProductListQuery query;

	private final CompanyRepository companies;

	CompanyProductListService(CompanyProductListQuery query, CompanyRepository companies) {
		this.query = query;
		this.companies = companies;
	}

	/**
	 * 자사 상품 목록. 쿼리 파라미터는 문자열 그대로 받아 여기서 검사한다. 빈 문자열은 생략과 같다. 형식이 틀리면 틀린 항목을 모두
	 * {@code details.fields}에 담아 400 {@code INVALID_INPUT}.
	 * @param cursor 이전 응답의 nextCursor. 비어 있으면 처음부터
	 * @param size 1~100 정수. 비어 있으면 20
	 * @throws BusinessException 401 {@code UNAUTHORIZED}, 403 {@code FORBIDDEN}, 403 {@code ACCOUNT_SUSPENDED}, 400
	 * {@code INVALID_INPUT}
	 */
	@Transactional(readOnly = true)
	public CompanyProductPage list(AuthenticatedAccount account, String cursor, String size) {
		UUID companyId = Ownership.requireCompany(account);
		// 정지 기업의 남은 accessToken은 만료까지 유효하다. 목록은 계정 상태를 다시 확인한다(내리기 등 다른 기업 API는 이번 범위 밖).
		Company company = this.companies.findById(companyId)
			.orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
		if (company.isSuspended()) {
			throw new BusinessException(ErrorCode.ACCOUNT_SUSPENDED);
		}

		List<Map<String, String>> invalid = new ArrayList<>();
		ShoppingProductCursor after = null;
		if (!isBlank(cursor)) {
			after = ShoppingProductCursor.decode(cursor).orElse(null);
			if (after == null) {
				invalid.add(field("cursor", "커서 값이 올바르지 않습니다."));
			}
		}
		int pageSize = DEFAULT_PAGE_SIZE;
		if (!isBlank(size)) {
			Integer parsed = parseInt(size.strip());
			if (parsed == null || parsed < 1 || parsed > MAX_PAGE_SIZE) {
				invalid.add(field("size", "size는 1~" + MAX_PAGE_SIZE + " 사이 정수로 입력해 주세요."));
			}
			else {
				pageSize = parsed;
			}
		}
		if (!invalid.isEmpty()) {
			throw new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
					Map.of("fields", invalid));
		}

		// 한 행 더 읽어 다음 페이지가 있는지 본다.
		List<CompanyProductListItem> rows = this.query.find(companyId, after, pageSize + 1);
		if (rows.size() <= pageSize) {
			return new CompanyProductPage(rows, null);
		}
		List<CompanyProductListItem> page = rows.subList(0, pageSize);
		CompanyProductListItem last = page.get(page.size() - 1);
		return new CompanyProductPage(page, new ShoppingProductCursor(last.listedAt(), last.id()).encode());
	}

	/** int 범위의 10진 정수가 아니면 {@code null}. */
	private static Integer parseInt(String value) {
		try {
			return Integer.parseInt(value);
		}
		catch (NumberFormatException ex) {
			return null;
		}
	}

	private static Map<String, String> field(String name, String reason) {
		return Map.of("field", name, "reason", reason);
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

	public record CompanyProductPage(List<CompanyProductListItem> items, String nextCursor) {
	}

}
