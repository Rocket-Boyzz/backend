package com.naeilmarket.rocket.ideaanalysis.service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

import org.springframework.stereotype.Component;

import com.naeilmarket.rocket.ideaanalysis.service.NaverResults.CompoundGroup;
import com.naeilmarket.rocket.ideaanalysis.service.NaverResults.CompoundItem;
import com.naeilmarket.rocket.ideaanalysis.service.NaverResults.ElementItem;
import com.naeilmarket.rocket.ideaanalysis.service.NaverResults.ElementsGroup;
import com.naeilmarket.rocket.ideaanalysis.service.NaverResults.Group;
import com.naeilmarket.rocket.ideaanalysis.service.NaverResults.SearchVolume;
import com.naeilmarket.rocket.naver.GroupPoint;
import com.naeilmarket.rocket.naver.KeywordVolume;
import com.naeilmarket.rocket.naver.NaverDatalabClient;
import com.naeilmarket.rocket.naver.NaverErrorCode;
import com.naeilmarket.rocket.naver.NaverPeriod;
import com.naeilmarket.rocket.naver.NaverProperties;
import com.naeilmarket.rocket.naver.NaverResult;
import com.naeilmarket.rocket.naver.NaverSearchAdClient;
import com.naeilmarket.rocket.naver.TrendPoint;

/**
 * AI가 기다리며 준 1차 결과(분류·요소·합성어 후보·조합)로 네이버를 조회해 AI에 보낼 본문({@link NaverResults})을 만든다(ROC-195,
 * docs/adr/2026-11-04-idea-analysis.md). 스레드풀에서 부르고, 요청은 차례로 보낸다(호출 한도를 아끼고 순서를 예측할 수 있게).
 *
 * <ul>
 * <li><b>elements 그룹</b>: 식품 분야({@code rocket.naver.datalab.food-category-code}) 한 요청에 요소 term(최대 5개, 요소 순서 그대로)을
 * {@code queriedTerm = term}으로 조회한다. 대체 낱말(alternatives)은 쓰지 않는다(같은 요청 안에서만 지수를 비교할 수 있다). 값이 없으면
 * {@code no_data}. 성별·연령은 상품 종류(product)가 아니고 추이가 {@code ok}인 요소만 조회하고, 그 조회가 실패하면 빈 목록이다(항목 상태는 추이 기준).</li>
 * <li><b>compound 그룹</b>(0~1개): 분류된 세부 카테고리 분야 한 요청. 상품 종류는 첫 product 요소의 term, 없으면 세부 카테고리 이름이다. 재료·형태 요소마다
 * (최대 4개) 그 상품 종류의 합성어 후보 첫 번째(없으면 첫 후보의 첫 번째)를 조회한다. 항목이 없거나 카테고리 코드가 없으면 그룹을 뺀다.</li>
 * <li><b>검색 수</b>: 검색광고 키가 모두 있을 때만. 요소 → 조합 → 합성어 순서로 (종류, 낱말)이 겹치지 않게 최대 20개를, 공백을 뺀 힌트 5개씩
 * 묶어 조회한다. 공백을 빼고 대소문자를 무시해 같은 키워드가 있으면 {@code ok}, 없으면 {@code no_data}, 그 묶음 요청이 실패하면 {@code failed}다.</li>
 * <li>네이버가 모두 실패해도 예외를 던지지 않는다. 항목별 {@code failed}로 보내 AI가 흐름을 계속한다(공통 ADR-014·025, {@code TREND_API_FAILED}를 쓰지 않음).
 * 단계(요소 추이·성별·연령·합성어·검색광고 묶음)마다 예외를 따로 잡아 그 단계의 항목만 {@code failed}({@code HTTP_ERROR})로 바꾸므로, 쓸 요소가 있으면
 * 본문은 늘 만들어진다.</li>
 * <li>검색광고 힌트는 공백·쉼표를 빼고, 한글·영문·숫자 밖의 문자가 남는 낱말은 조회하지 않고 {@code searchVolume}에서도 뺀다.</li>
 * </ul>
 * 한 줄 소개·검색어는 로그에 남기지 않는다(개수·상태만).
 */
@Component
class NaverResultsCollector {

	private static final Logger logger = LoggerFactory.getLogger(NaverResultsCollector.class);

	/** elements 그룹이 조회하는 분야 이름. AI 트렌드 해석은 이 이름으로 "식품 분야 기준"이라고 쓴다. */
	static final String FOOD_CATEGORY_NAME = "식품";

	static final String STATUS_OK = "ok";

	static final String STATUS_NO_DATA = "no_data";

	static final String STATUS_FAILED = "failed";

	/** 요소 종류(ai#72 {@code ElementType}). 이 밖의 값은 {@code unknown}으로 보낸다(AI가 모르는 값이면 본문 전체를 거절한다). */
	private static final Set<String> ELEMENT_TYPES = Set.of("product", "ingredient", "form", "unknown");

	private static final String PRODUCT = "product";

	private static final Set<String> COMPOUND_SOURCE_TYPES = Set.of("ingredient", "form");

	/** AI 입력 상한(ai#72): term·queriedTerm 20자, 분야 이름 50자, compound 항목 4개, 검색 수 20개. */
	static final int TERM_MAX_LENGTH = 20;

	static final int CATEGORY_NAME_MAX_LENGTH = 50;

	static final int MAX_COMPOUND_ITEMS = 4;

	static final int MAX_SEARCH_VOLUMES = 20;

	private final NaverDatalabClient datalab;

	private final NaverSearchAdClient searchAd;

	private final NaverProperties properties;

	private final Clock clock;

	NaverResultsCollector(NaverDatalabClient datalab, NaverSearchAdClient searchAd, NaverProperties properties,
			Clock clock) {
		this.datalab = datalab;
		this.searchAd = searchAd;
		this.properties = properties;
		this.clock = clock;
	}

	/**
	 * @param phaseOne AI가 {@code WAITING}으로 준 {@code result}({@code category}·{@code elements}·{@code combinations} 등)
	 * @throws IllegalArgumentException 1차 결과에 쓸 수 있는 요소가 없을 때(AI 계약과 어긋남)
	 */
	NaverResults collect(JsonNode phaseOne, String requestId) {
		List<Element> elements = elements(phaseOne);
		if (elements.isEmpty()) {
			throw new IllegalArgumentException("phase one result has no usable elements");
		}
		NaverPeriod period = NaverPeriod.lastWeeks(this.clock, this.properties.trendWeeks());
		List<Group> groups = new ArrayList<>();
		groups.add(elementsGroup(elements, period, requestId));
		CompoundGroup compound;
		try {
			compound = compoundGroup(phaseOne.get("category"), elements, period, requestId);
		}
		catch (RuntimeException ex) {
			// 1차 결과의 합성어 후보 모양이 예상과 다르다. 합성어 그룹만 빼고 나머지는 보낸다.
			logger.warn("compound group skipped: requestId={} reason={}", requestId, ex.getClass().getSimpleName());
			compound = null;
		}
		if (compound != null) {
			groups.add(compound);
		}
		List<SearchVolume> volumes = searchVolumes(elements, combinations(phaseOne), compound, requestId);
		logger.info("naver results collected: requestId={} elements={} compound={} searchVolume={}", requestId,
				elements.size(), (compound != null) ? compound.items().size() : 0, volumes.size());
		return new NaverResults(new NaverResults.Period(period.startDate().toString(), period.endDate().toString(),
				NaverPeriod.TIME_UNIT), groups, volumes);
	}

	/**
	 * 최소 본문: 같은 기간, elements 그룹의 항목을 모두 {@code failed}({@code HTTP_ERROR})·빈 값으로, compound 그룹 없이, 검색 수 없이 만든다.
	 * 네이버를 부르지 않는다. AI가 정상 본문을 400으로 거절했거나 본문을 만들다 예상하지 못한 오류가 났을 때 한 번 보내, AI가 고정 문장(template)으로
	 * 작업을 끝내게 한다.
	 * @throws IllegalArgumentException 1차 결과에 쓸 수 있는 요소가 없을 때(elements 그룹은 항목이 1개 이상이어야 한다)
	 */
	NaverResults minimal(JsonNode phaseOne) {
		List<Element> elements = elements(phaseOne);
		if (elements.isEmpty()) {
			throw new IllegalArgumentException("phase one result has no usable elements");
		}
		NaverPeriod period = NaverPeriod.lastWeeks(this.clock, this.properties.trendWeeks());
		List<ElementItem> items = elements.stream()
			.map((element) -> failedElement(element, NaverErrorCode.HTTP_ERROR))
			.toList();
		return new NaverResults(new NaverResults.Period(period.startDate().toString(), period.endDate().toString(),
				NaverPeriod.TIME_UNIT), List.of(new ElementsGroup("elements", FOOD_CATEGORY_NAME, items)), List.of());
	}

	private ElementsGroup elementsGroup(List<Element> elements, NaverPeriod period, String requestId) {
		String food = this.properties.datalab().foodCategoryCode();
		NaverResult<Map<String, List<TrendPoint>>> trends = isolated("elements", requestId,
				() -> this.datalab.keywordTrends(food, elements.stream().map(Element::term).toList(), period, requestId));
		List<ElementItem> items = new ArrayList<>();
		for (Element element : elements) {
			if (!trends.isOk()) {
				items.add(failedElement(element, trends.error()));
				continue;
			}
			List<TrendPoint> weekly = trends.value().getOrDefault(element.term(), List.of());
			if (weekly.isEmpty()) {
				items.add(new ElementItem(element.term(), element.term(), element.type(), STATUS_NO_DATA, null,
						List.of(), List.of(), List.of()));
				continue;
			}
			List<GroupPoint> gender = List.of();
			List<GroupPoint> age = List.of();
			if (!PRODUCT.equals(element.type())) {
				gender = orEmpty(isolated("gender", requestId,
						() -> this.datalab.genderRatios(food, element.term(), period, requestId)));
				age = orEmpty(isolated("age", requestId,
						() -> this.datalab.ageRatios(food, element.term(), period, requestId)));
			}
			items.add(new ElementItem(element.term(), element.term(), element.type(), STATUS_OK, null, weekly, gender,
					age));
		}
		return new ElementsGroup("elements", FOOD_CATEGORY_NAME, items);
	}

	/**
	 * 합성어 그룹. 만들 수 없으면 {@code null}(그룹을 뺀다).
	 */
	private CompoundGroup compoundGroup(JsonNode category, List<Element> elements, NaverPeriod period,
			String requestId) {
		String leafName = leafName(category);
		String productTerm = elements.stream()
			.filter((element) -> PRODUCT.equals(element.type()))
			.map(Element::term)
			.findFirst()
			.orElse(leafName);
		Map<String, String> queried = new LinkedHashMap<>();
		for (Element element : elements) {
			if (queried.size() == MAX_COMPOUND_ITEMS) {
				break;
			}
			if (!COMPOUND_SOURCE_TYPES.contains(element.type())) {
				continue;
			}
			String compound = compoundTerm(element.candidates(), productTerm);
			if (compound != null && !queried.containsValue(compound)) {
				queried.put(element.term(), compound);
			}
		}
		if (queried.isEmpty()) {
			return null;
		}
		String code = text(category, "naverCategoryCode");
		if (code == null || leafName == null || leafName.length() > CATEGORY_NAME_MAX_LENGTH || productTerm == null
				|| productTerm.length() > TERM_MAX_LENGTH) {
			logger.warn("compound group skipped: requestId={} reason=classified category has no usable naver code or name",
					requestId);
			return null;
		}
		NaverResult<Map<String, List<TrendPoint>>> trends = isolated("compound", requestId,
				() -> this.datalab.keywordTrends(code, List.copyOf(queried.values()), period, requestId));
		Map<String, String> types = new HashMap<>();
		elements.forEach((element) -> types.put(element.term(), element.type()));
		List<CompoundItem> items = new ArrayList<>();
		queried.forEach((term, compound) -> {
			String type = types.get(term);
			if (!trends.isOk()) {
				items.add(new CompoundItem(term, compound, type, STATUS_FAILED, trends.error().name(), List.of(compound),
						List.of()));
				return;
			}
			List<TrendPoint> weekly = trends.value().getOrDefault(compound, List.of());
			items.add(new CompoundItem(term, compound, type, weekly.isEmpty() ? STATUS_NO_DATA : STATUS_OK, null,
					List.of(compound), weekly));
		});
		return new CompoundGroup("compound", leafName, productTerm, items);
	}

	/**
	 * 요소의 합성어 후보 중 상품 종류가 {@code productTerm}인 후보의 첫 낱말. 그런 후보가 없으면 첫 후보의 첫 낱말. 쓸 수 없으면 {@code null}.
	 */
	private static String compoundTerm(JsonNode candidates, String productTerm) {
		if (candidates == null || !candidates.isArray() || candidates.isEmpty()) {
			return null;
		}
		JsonNode chosen = candidates.get(0);
		for (JsonNode candidate : candidates) {
			if (productTerm != null && productTerm.equals(text(candidate, "product"))) {
				chosen = candidate;
				break;
			}
		}
		JsonNode terms = chosen.get("terms");
		if (terms == null || !terms.isArray() || terms.isEmpty() || !terms.get(0).isString()) {
			return null;
		}
		String term = terms.get(0).stringValue().strip();
		return (term.isEmpty() || term.length() > TERM_MAX_LENGTH) ? null : term;
	}

	private List<SearchVolume> searchVolumes(List<Element> elements, List<String> combinations,
			CompoundGroup compound, String requestId) {
		if (!this.searchAd.isConfigured()) {
			return List.of();
		}
		Set<Target> targets = new LinkedHashSet<>();
		elements.forEach((element) -> targets.add(new Target("element", element.term())));
		combinations.forEach((combination) -> targets.add(new Target("combination", combination)));
		if (compound != null) {
			compound.items().forEach((item) -> targets.add(new Target("compound", item.queriedTerm())));
		}
		// 검색광고가 받을 수 없는 문자가 남는 낱말은 조회하지 않고 searchVolume에서도 뺀다(조회하지 않은 값을 no_data로 보이지 않는다).
		List<Target> limited = targets.stream()
			.filter((target) -> NaverSearchAdClient.isSupportedHint(NaverSearchAdClient.normalizeHint(target.term())))
			.limit(MAX_SEARCH_VOLUMES)
			.toList();
		List<String> hints = limited.stream()
			.map((target) -> NaverSearchAdClient.normalizeHint(target.term()))
			.distinct()
			.toList();

		// 힌트(공백·쉼표 뺀 낱말) → 조회 결과. 실패한 묶음의 힌트는 따로 둔다.
		Map<String, KeywordVolume> found = new HashMap<>();
		Set<String> failedHints = new LinkedHashSet<>();
		for (int from = 0; from < hints.size(); from += NaverSearchAdClient.MAX_HINTS) {
			List<String> batch = hints.subList(from, Math.min(from + NaverSearchAdClient.MAX_HINTS, hints.size()));
			NaverResult<List<KeywordVolume>> result = isolated("keywordstool", requestId,
					() -> this.searchAd.keywordVolumes(batch, requestId));
			if (!result.isOk()) {
				failedHints.addAll(batch);
				continue;
			}
			for (KeywordVolume volume : result.value()) {
				String key = normalize(volume.relKeyword());
				if (batch.stream().anyMatch((hint) -> normalize(hint).equals(key))) {
					found.putIfAbsent(key, volume);
				}
			}
		}
		List<SearchVolume> volumes = new ArrayList<>();
		for (Target target : limited) {
			String hint = NaverSearchAdClient.normalizeHint(target.term());
			if (failedHints.contains(hint)) {
				volumes.add(new SearchVolume(target.term(), target.kind(), STATUS_FAILED, null, null));
				continue;
			}
			KeywordVolume volume = found.get(normalize(hint));
			if (volume == null) {
				volumes.add(new SearchVolume(target.term(), target.kind(), STATUS_NO_DATA, null, null));
				continue;
			}
			volumes.add(new SearchVolume(target.term(), target.kind(), STATUS_OK, volume.monthlyPc(),
					volume.monthlyMobile()));
		}
		return volumes;
	}

	/**
	 * 네이버 요청 하나를 단계별로 격리한다. 예상하지 못한 예외가 나도 수집 전체를 끝내지 않고 그 요청의 실패({@code HTTP_ERROR})로 바꾼다. 그래야
	 * 본문이 늘 만들어지고, 만든 본문은 기록에 남아 다음 시도가 네이버를 다시 부르지 않는다.
	 */
	private static <T> NaverResult<T> isolated(String stage, String requestId, Supplier<NaverResult<T>> call) {
		try {
			return call.get();
		}
		catch (RuntimeException ex) {
			logger.warn("naver stage failed unexpectedly; marking its items failed: stage={} requestId={} reason={}", stage,
					requestId, ex.getClass().getSimpleName());
			return NaverResult.failed(NaverErrorCode.HTTP_ERROR);
		}
	}

	private static ElementItem failedElement(Element element, NaverErrorCode error) {
		return new ElementItem(element.term(), element.term(), element.type(), STATUS_FAILED, error.name(), List.of(),
				List.of(), List.of());
	}

	/** 1차 결과의 요소. term이 비었거나 20자를 넘거나 겹치는 요소는 뺀다(최대 5개, 순서 그대로). */
	private static List<Element> elements(JsonNode phaseOne) {
		JsonNode nodes = (phaseOne != null) ? phaseOne.get("elements") : null;
		if (nodes == null || !nodes.isArray()) {
			return List.of();
		}
		List<Element> elements = new ArrayList<>();
		Set<String> seen = new LinkedHashSet<>();
		for (JsonNode node : nodes) {
			if (elements.size() == NaverDatalabClient.MAX_KEYWORD_GROUPS) {
				break;
			}
			String term = text(node, "term");
			if (term == null || term.length() > TERM_MAX_LENGTH || !seen.add(term)) {
				continue;
			}
			String type = text(node, "type");
			elements.add(new Element(term, ELEMENT_TYPES.contains(type) ? type : "unknown", node.get("compoundCandidates")));
		}
		return elements;
	}

	private static List<String> combinations(JsonNode phaseOne) {
		JsonNode nodes = phaseOne.get("combinations");
		if (nodes == null || !nodes.isArray()) {
			return List.of();
		}
		List<String> combinations = new ArrayList<>();
		for (JsonNode node : nodes) {
			if (node.isString() && !node.stringValue().isBlank() && node.stringValue().strip().length() <= TERM_MAX_LENGTH) {
				combinations.add(node.stringValue().strip());
			}
		}
		return combinations;
	}

	/** 분류된 세부 카테고리 이름(경로의 마지막). 없으면 {@code null}. */
	private static String leafName(JsonNode category) {
		JsonNode path = (category != null) ? category.get("path") : null;
		if (path == null || !path.isArray() || path.isEmpty()) {
			return null;
		}
		JsonNode last = path.get(path.size() - 1);
		return (last.isString() && !last.stringValue().isBlank()) ? last.stringValue().strip() : null;
	}

	private static <T> List<T> orEmpty(NaverResult<List<T>> result) {
		return result.isOk() ? result.value() : List.of();
	}

	private static String text(JsonNode node, String field) {
		if (node == null || !node.isObject()) {
			return null;
		}
		JsonNode value = node.get(field);
		if (value == null || !value.isString() || value.stringValue().isBlank()) {
			return null;
		}
		return value.stringValue().strip();
	}

	/** 공백·쉼표를 빼고 대소문자를 무시해 비교한다(네이버가 relKeyword를 공백 없이 대문자로 줄 수 있다). */
	private static String normalize(String keyword) {
		return NaverSearchAdClient.normalizeHint(keyword).toLowerCase(Locale.ROOT);
	}

	/** 1차 결과의 요소 하나. 검색어가 들어 있어 로그에 남기지 않는다. */
	private record Element(String term, String type, JsonNode candidates) {

		@Override
		public String toString() {
			return "Element[type=" + this.type + "]";
		}

	}

	private record Target(String kind, String term) {

	}

}
