package com.naeilmarket.rocket.shopping.service;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Component;

import com.naeilmarket.rocket.shopping.persistence.ShoppingProductCursor;
import com.naeilmarket.rocket.shopping.persistence.ShoppingProductQuery;
import com.naeilmarket.rocket.shopping.persistence.ShoppingProductQuery.ListedRow;
import com.naeilmarket.rocket.shopping.search.SearchTerms;
import com.naeilmarket.rocket.shopping.search.SearchText;
import com.naeilmarket.rocket.shopping.search.SynonymDictionary;
import com.naeilmarket.rocket.shopping.search.TypoCorrector;
import com.naeilmarket.rocket.shopping.search.TypoCorrector.LengthRange;

/**
 * 장보기 상품 목록의 검색 순서(docs/adr/2026-11-11-shopping-search-synonyms-typo.md, ROC-284).
 *
 * <ol>
 * <li>검색어를 정규화(소문자, 공백 제거)하고 동의어 변형과 카테고리 이름 일치를 붙여 목록을 읽는다.</li>
 * <li>한 건이라도 나오면 그대로 돌려준다. 교정 단계는 결과가 0건일 때만 돈다.</li>
 * <li>0건일 때 "원래 검색어로는 진열 상품 전체에 아무것도 없는지"를 카테고리·커서 없는 exists 쿼리로 확인한다. 이 카테고리 안에서만 없거나
 * 커서가 마지막 페이지를 지난 것이면 교정하지 않는다. 그래야 교정한 결과의 2페이지 이후도 같은 교정어로 이어지고, 원래 결과가 있는
 * 검색어는 교정되지 않는다. (카테고리·커서가 없는 첫 요청이 0건이면 전체에 없다는 뜻이라 exists를 생략한다.)</li>
 * <li>전체에 없으면 아는 낱말 사전(동의어·카테고리 이름·진열 상품명 낱말)에서 가장 가까운 낱말로 바꿔 1을 다시 한다. 가까운 낱말이 없으면
 * 빈 목록이다.</li>
 * </ol>
 *
 * 교정어는 응답에 넣지 않는다.
 */
@Component
class ShoppingProductSearch {

	private static final Logger logger = LoggerFactory.getLogger(ShoppingProductSearch.class);

	private final ShoppingProductQuery query;

	private final SynonymDictionary synonyms;

	ShoppingProductSearch(ShoppingProductQuery query, SynonymDictionary synonyms) {
		this.query = query;
		this.synonyms = synonyms;
	}

	/**
	 * @param keyword 앞뒤 공백을 지운 검색어. {@code null}이면 검색 조건 없이 전체
	 */
	List<ListedRow> findListed(Integer categoryId, String keyword, ShoppingProductCursor after, int limit) {
		String normalized = (keyword != null) ? SearchText.normalize(keyword) : "";
		// 공백 문자뿐인 검색어(앞뒤 strip이 지우지 못하는 NBSP 등)는 검색어가 없는 것과 같다.
		if (normalized.isEmpty()) {
			return this.query.findListed(categoryId, null, after, limit);
		}
		SearchTerms original = SearchTerms.of(normalized, this.synonyms);
		List<ListedRow> rows = this.query.findListed(categoryId, original, after, limit);
		if (!rows.isEmpty()) {
			return rows;
		}
		boolean narrowed = categoryId != null || after != null;
		if (narrowed && this.query.existsListed(original)) {
			return rows;
		}
		Optional<String> corrected = correct(normalized);
		if (corrected.isEmpty()) {
			return rows;
		}
		// 교정어는 진열 상품명·사전의 낱말이라 개인정보가 아니다. 사용자가 친 원래 검색어는 남기지 않는다.
		logger.debug("검색 결과가 없어 교정어로 다시 찾았습니다. corrected={}", corrected.get());
		return this.query.findListed(categoryId, SearchTerms.of(corrected.get(), this.synonyms), after, limit);
	}

	private Optional<String> correct(String normalized) {
		if (SearchText.length(normalized) < TypoCorrector.MIN_QUERY_LENGTH) {
			return Optional.empty();
		}
		LengthRange range = TypoCorrector.candidateLengthRange(normalized);
		Set<String> priorityWords = new HashSet<>(this.synonyms.words());
		priorityWords.addAll(this.query.findCategoryWords(range.min(), range.max()));
		Set<String> productWords = this.query.findListedProductWords(range.min(), range.max());
		return TypoCorrector.correct(normalized, priorityWords, productWords);
	}

}
