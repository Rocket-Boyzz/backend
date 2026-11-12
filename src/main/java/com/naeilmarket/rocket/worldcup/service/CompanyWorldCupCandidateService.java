package com.naeilmarket.rocket.worldcup.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.shopping.persistence.ShoppingProductCursor;
import com.naeilmarket.rocket.shopping.search.SearchText;
import com.naeilmarket.rocket.worldcup.dto.WorldCupCandidateItem;
import com.naeilmarket.rocket.worldcup.persistence.WorldCupProductQuery;
import com.naeilmarket.rocket.worldcup.persistence.WorldCupProductQuery.Row;

/**
 * 기업이 월드컵 후보로 고를 상품 목록(ROC-287, 공통 ADR-070 제안, ADR 2026-11-12-company-world-cup-api).
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>{@code type}은 필수다. {@code upcoming}은 토큰의 기업의 진열 중 테스트 상품만, {@code existing}은 진열 중인 기존 상품(카테고리·회사
 * 제한 없음)이다. 둘을 섞어 주지 않는다. 다른 기업의 테스트 상품은 어떤 경우에도 나오지 않는다.</li>
 * <li>확인 순서는 자사 상품 목록과 같다: 기업 아님 403 → 기업 계정 없음 401 → 정지 기업 403 {@code ACCOUNT_SUSPENDED} → 입력 오류 400
 * {@code INVALID_INPUT}(틀린 항목을 모두 {@code details.fields}에).</li>
 * <li>{@code categoryId}(ROC-312)는 선택이다. 장보기 목록의 {@code categoryId}와 같은 규칙이다: 그 카테고리와 모든 하위
 * 카테고리의 상품, 형식이 맞는데 없는 카테고리면 오류가 아니라 빈 목록, 빈 문자열은 생략과 같다. {@code type}·{@code keyword}와
 * AND다.</li>
 * <li>정렬은 {@code listedAt} 내림차순, 같으면 {@code id} 내림차순이고 커서는 장보기 목록의 {@link ShoppingProductCursor}를 그대로
 * 쓴다(같은 키).</li>
 * </ul>
 */
@Service
public class CompanyWorldCupCandidateService {

	static final int DEFAULT_PAGE_SIZE = 20;

	static final int MAX_PAGE_SIZE = 100;

	/** 앞뒤 공백을 지운 뒤 코드 포인트 수 기준. 장보기 검색과 같다(ROC-125). */
	static final int MAX_KEYWORD_LENGTH = 50;

	static final String TYPE_UPCOMING = "upcoming";

	static final String TYPE_EXISTING = "existing";

	private static final char NUL = '\u0000';

	private final ActiveCompanyGuard guard;

	private final WorldCupProductQuery query;

	CompanyWorldCupCandidateService(ActiveCompanyGuard guard, WorldCupProductQuery query) {
		this.guard = guard;
		this.query = query;
	}

	/**
	 * 후보 목록. 쿼리 파라미터는 문자열 그대로 받아 여기서 검사한다.
	 * @param type {@code upcoming} 또는 {@code existing}. 없거나 다른 값이면 오류
	 * @param categoryId 정수(int 범위). 이 카테고리와 그 아래 모든 하위 카테고리의 상품만(장보기 목록과 같은 규칙). 없는 카테고리면
	 * 빈 목록(장보기와 같다). 비어 있으면 전체
	 * @param keyword 상품명 부분 일치(대소문자·띄어쓰기 무시). 앞뒤 공백을 지우고 비면 전체. NUL 문자가 있거나 50자(코드 포인트)를
	 * 넘으면 오류. {@code categoryId}와 AND
	 * @param cursor 이전 응답의 nextCursor. 비어 있으면 처음부터. 필터를 바꾸면 처음부터 다시 조회해야 한다
	 * @param size 1~100 정수. 비어 있으면 20
	 * @throws BusinessException 401 {@code UNAUTHORIZED}, 403 {@code FORBIDDEN}, 403 {@code ACCOUNT_SUSPENDED}, 400
	 * {@code INVALID_INPUT}
	 */
	@Transactional(readOnly = true)
	public CandidatePage list(AuthenticatedAccount account, String type, String categoryId, String keyword,
			String cursor, String size) {
		UUID companyId = this.guard.requireActive(account);

		List<Map<String, String>> invalid = new ArrayList<>();
		if (!TYPE_UPCOMING.equals(type) && !TYPE_EXISTING.equals(type)) {
			invalid.add(field("type", "type은 upcoming 또는 existing으로 입력해 주세요."));
		}
		Integer categoryFilter = null;
		if (!isBlank(categoryId)) {
			categoryFilter = parseInt(categoryId.strip());
			if (categoryFilter == null) {
				invalid.add(field("categoryId", "categoryId는 정수로 입력해 주세요."));
			}
		}
		String keywordFilter = isBlank(keyword) ? null : keyword.strip();
		// PostgreSQL 문자열은 NUL(0x00)을 담을 수 없어 그대로 넘기면 DB 오류(500)가 난다. 입력 오류로 거부한다.
		if (keywordFilter != null && keywordFilter.indexOf(NUL) >= 0) {
			invalid.add(field("keyword", "검색어에 사용할 수 없는 문자가 있습니다."));
		}
		else if (keywordFilter != null && SearchText.length(keywordFilter) > MAX_KEYWORD_LENGTH) {
			invalid.add(field("keyword", "검색어는 " + MAX_KEYWORD_LENGTH + "자 이하로 입력해 주세요."));
		}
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

		// 공백 문자뿐인 검색어(앞뒤 strip이 지우지 못하는 NBSP 등)는 검색어가 없는 것과 같다(장보기 검색과 같음).
		String normalized = (keywordFilter != null) ? SearchText.normalize(keywordFilter) : "";
		// 한 행 더 읽어 다음 페이지가 있는지 본다.
		List<Row> rows = this.query.find(companyId, type, categoryFilter, normalized.isEmpty() ? null : normalized,
				after, pageSize + 1);
		if (rows.size() <= pageSize) {
			return new CandidatePage(rows.stream().map(Row::item).toList(), null);
		}
		List<Row> page = rows.subList(0, pageSize);
		return new CandidatePage(page.stream().map(Row::item).toList(), page.get(page.size() - 1).cursor().encode());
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

	public record CandidatePage(List<WorldCupCandidateItem> items, String nextCursor) {
	}

}
