package com.naeilmarket.rocket.shopping.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.shopping.dto.ShoppingProductDetail;
import com.naeilmarket.rocket.shopping.dto.ShoppingProductItem;
import com.naeilmarket.rocket.shopping.persistence.ShoppingProductCursor;
import com.naeilmarket.rocket.shopping.persistence.ShoppingProductQuery;
import com.naeilmarket.rocket.shopping.persistence.ShoppingProductQuery.ListedRow;

/**
 * 장보기 상품 목록·상세(API 명세서 §8). 소비자·운영자 모두 같은 결과를 받는다.
 *
 * <p>
 * 노출 조건은 {@code product.status = 'listed'} 하나다. 카테고리의 {@code isOpen}과 기업 정지 여부는 보지 않는다.
 */
@Service
public class ShoppingProductService {

	static final int DEFAULT_PAGE_SIZE = 20;

	static final int MAX_PAGE_SIZE = 100;

	/** 앞뒤 공백을 지운 뒤 코드 포인트 수 기준(ROC-125, docs/adr/2026-11-02-shopping-search.md). */
	static final int MAX_KEYWORD_LENGTH = 50;

	private static final char NUL = '\u0000';

	private final ShoppingProductQuery query;

	private final ShoppingProductSearch search;

	ShoppingProductService(ShoppingProductQuery query, ShoppingProductSearch search) {
		this.query = query;
		this.search = search;
	}

	/**
	 * 진열 중인 상품 목록. 쿼리 파라미터는 문자열 그대로 받아 여기서 검사한다. 빈 문자열은 생략과 같다. 값 형식이 틀리면 틀린 항목을 모두
	 * {@code details.fields}에 담아 400 {@code INVALID_INPUT}.
	 * @param categoryId 정수. 이 카테고리와 그 아래 모든 하위 카테고리의 상품만. 없는 카테고리면 빈 목록. 비어 있으면 전체
	 * @param keyword 상품명 또는 keywords 원소 중 하나라도 이 값을 포함하는 상품만(대소문자·띄어쓰기 무시). 같은 뜻의 낱말(동의어)과
	 * 이름에 이 값이 들어 있는 카테고리(와 하위 카테고리)의 상품도 찾고, 진열 상품 전체에서 한 건도 없으면 가장 가까운 낱말로 오타를 고쳐 다시
	 * 찾는다(ROC-284, {@link ShoppingProductSearch}). 앞뒤 공백을 지우고, 비면 전체. NUL 문자가 있거나 50자(코드 포인트)를 넘으면 오류
	 * @param cursor 이전 응답의 nextCursor. 비어 있으면 처음부터
	 * @param size 1~100 정수. 비어 있으면 20
	 */
	@Transactional(readOnly = true)
	public ShoppingProductPage list(String categoryId, String keyword, String cursor, String size) {
		List<Map<String, String>> invalid = new ArrayList<>();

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
		// 화면 글자 수와 맞추려고 UTF-16 길이가 아니라 코드 포인트로 센다. 한 항목에 오류는 하나만 담아 NUL 오류가 먼저다.
		else if (keywordFilter != null
				&& keywordFilter.codePointCount(0, keywordFilter.length()) > MAX_KEYWORD_LENGTH) {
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

		// 한 행 더 읽어 다음 페이지가 있는지 본다.
		List<ListedRow> rows = this.search.findListed(categoryFilter, keywordFilter, after, pageSize + 1);
		if (rows.size() <= pageSize) {
			return new ShoppingProductPage(rows.stream().map(ListedRow::item).toList(), null);
		}
		List<ListedRow> page = rows.subList(0, pageSize);
		return new ShoppingProductPage(page.stream().map(ListedRow::item).toList(),
				page.get(page.size() - 1).cursor().encode());
	}

	/**
	 * 진열 중인 상품 상세.
	 * @throws BusinessException 없거나 진열 중이 아니면 404 {@code PRODUCT_NOT_FOUND}
	 */
	@Transactional(readOnly = true)
	public ShoppingProductDetail detail(UUID productId) {
		return this.query.findListedDetail(productId)
			.orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_NOT_FOUND));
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

	public record ShoppingProductPage(List<ShoppingProductItem> items, String nextCursor) {
	}

}
