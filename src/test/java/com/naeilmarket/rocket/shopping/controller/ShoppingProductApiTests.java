package com.naeilmarket.rocket.shopping.controller;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.shopping.persistence.ShoppingProductCursor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 공개 상품 목록·상세 API(API 명세서 §8)를 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 *
 * <p>
 * 카테고리·이미지·상품은 테스트마다 새로 넣는다. 다른 테스트가 넣은 상품과 섞이지 않도록 목록은 그 테스트의 카테고리나 고유 키워드로
 * 좁혀 보거나, 필터 없이 볼 때는 nextCursor를 따라 끝까지 읽어 확인한다.
 *
 * <p>
 * 이미지 공개 주소 앞부분은 끝에 {@code /}를 붙여 설정해, 응답의 imageUrl이 설정값과 storageKey를 {@code /} 하나로 잇는지 본다.
 */
@SpringBootTest(properties = "rocket.storage.public-base-url=" + ShoppingProductApiTests.IMAGE_BASE_URL + "/")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ShoppingProductApiTests {

	static final String IMAGE_BASE_URL = "https://cdn.test.example/images";

	private static final String PRODUCTS = "/api/v1/products";

	// 카테고리 시드(V12)의 네이버 코드. ROC-284 카테고리 이름 검색 테스트가 쓴다.
	private static final String CODE_DUMPLING = "50001871"; // 만두/딤섬

	private static final String CODE_PIZZA = "50001867"; // 피자

	private static final String CODE_TOPOKKI = "50012340"; // 떡볶이

	private static final String CODE_RAMEN_GROUP = "50013960"; // 라면/면류

	private static final String CODE_BAG_RAMEN = "50013941"; // 봉지라면

	private static final String CODE_CUP_RAMEN = "50014000"; // 컵라면

	private static final String CODE_COOKIE = "50022679"; // 쿠키/비스킷

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	// ===== 목록: 진열 상태 =====

	@Test
	@DisplayName("목록에는 status가 listed인 상품만 나오고 hidden 상품은 빠진다")
	void listReturnsOnlyListedProducts() throws Exception {
		int categoryId = insertCategory();
		UUID listed = product(categoryId).insert();
		UUID hidden = product(categoryId).status("hidden").insert();

		List<String> ids = listAllIds("");

		assertThat(ids).contains(listed.toString()).doesNotContain(hidden.toString());
	}

	// ===== 목록: categoryId =====

	@Test
	@DisplayName("ROC-125: 대분류로 조회하면 그 아래 모든 중분류·세부 카테고리 상품이 나오고 다른 대분류 상품은 빠진다")
	void listByTopCategoryIncludesAllDescendants() throws Exception {
		CategoryTree tree = insertCategoryTree();
		UUID inLeafA1 = product(tree.leafA1()).insert();
		UUID inLeafA2 = product(tree.leafA2()).insert();
		UUID inLeafB1 = product(tree.leafB1()).insert();
		product(tree.otherLeaf()).insert();

		assertThat(listAllIds("categoryId=" + tree.top())).containsExactlyInAnyOrder(inLeafA1.toString(),
				inLeafA2.toString(), inLeafB1.toString());
	}

	@Test
	@DisplayName("ROC-125: 중분류로 조회하면 그 아래 세부 카테고리 상품만 나오고 다른 중분류 상품은 섞이지 않는다")
	void listByMiddleCategoryIncludesOnlyItsLeaves() throws Exception {
		CategoryTree tree = insertCategoryTree();
		UUID inLeafA1 = product(tree.leafA1()).insert();
		UUID inLeafA2 = product(tree.leafA2()).insert();
		UUID inLeafB1 = product(tree.leafB1()).insert();
		product(tree.otherLeaf()).insert();

		assertThat(listAllIds("categoryId=" + tree.middleA())).containsExactlyInAnyOrder(inLeafA1.toString(),
				inLeafA2.toString());
		assertThat(listAllIds("categoryId=" + tree.middleB())).containsExactly(inLeafB1.toString());
	}

	@Test
	@DisplayName("ROC-125: 세부 카테고리로 조회하면 그 카테고리 상품만 나온다")
	void listByLeafCategoryReturnsOnlyThatCategory() throws Exception {
		CategoryTree tree = insertCategoryTree();
		UUID inLeafA1 = product(tree.leafA1()).insert();
		product(tree.leafA2()).insert();
		product(tree.leafB1()).insert();

		assertThat(listAllIds("categoryId=" + tree.leafA1())).containsExactly(inLeafA1.toString());
	}

	@Test
	@DisplayName("ROC-125: 상품이 달린 상위 카테고리로 조회해도 그 카테고리 자신의 상품이 함께 나온다")
	void listByCategoryIncludesItsOwnProducts() throws Exception {
		CategoryTree tree = insertCategoryTree();
		UUID onMiddle = product(tree.middleA()).insert();
		UUID inLeafA1 = product(tree.leafA1()).insert();

		assertThat(listAllIds("categoryId=" + tree.middleA())).containsExactlyInAnyOrder(onMiddle.toString(),
				inLeafA1.toString());
		assertThat(listAllIds("categoryId=" + tree.leafA1())).containsExactly(inLeafA1.toString());
	}

	@Test
	@Timeout(value = 60, unit = TimeUnit.SECONDS)
	@DisplayName("ROC-125: 카테고리 부모 관계가 순환해도 조회가 끝나고 순환 안의 상품은 한 번씩만 나온다")
	void listByCategoryTerminatesOnCycle() throws Exception {
		CategoryTree tree = insertCategoryTree();
		UUID onMiddleA = product(tree.middleA()).insert();
		UUID onMiddleB = product(tree.middleB()).insert();
		UUID inLeafA1 = product(tree.leafA1()).insert();
		UUID inLeafB1 = product(tree.leafB1()).insert();
		// 스키마는 순환을 막지 않는다. 잘못 적재된 데이터를 흉내 내려고 두 중분류를 서로의 부모로 바꾼다.
		String setParent = "update category set \"parentCategoryId\" = ? where id = ?";
		this.jdbc.update(setParent, tree.middleB(), tree.middleA());
		this.jdbc.update(setParent, tree.middleA(), tree.middleB());
		try {
			for (int categoryId : List.of(tree.middleA(), tree.middleB())) {
				assertThat(listAllIds("categoryId=" + categoryId)).as("categoryId=%d", categoryId)
					.containsExactlyInAnyOrder(onMiddleA.toString(), onMiddleB.toString(), inLeafA1.toString(),
							inLeafB1.toString());
			}
		}
		finally {
			// 다른 테스트가 같은 DB를 쓰므로 순환을 되돌린다.
			this.jdbc.update(setParent, tree.top(), tree.middleA());
			this.jdbc.update(setParent, tree.top(), tree.middleB());
		}
	}

	@Test
	@DisplayName("ROC-125: 없는 카테고리면 400이 아니라 빈 목록과 nextCursor null이다")
	void listUnknownCategoryIsEmpty() throws Exception {
		this.mvc.perform(asConsumer(get(PRODUCTS).param("categoryId", String.valueOf(Integer.MAX_VALUE))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items").isEmpty())
			.andExpect(jsonPath("$.nextCursor").isEmpty());
	}

	@Test
	@DisplayName("상품이 없는 카테고리면 빈 목록과 nextCursor null이다")
	void listEmptyCategory() throws Exception {
		int categoryId = insertCategory();

		this.mvc.perform(asConsumer(get(PRODUCTS).param("categoryId", String.valueOf(categoryId))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items").isEmpty())
			.andExpect(jsonPath("$.nextCursor").isEmpty());
	}

	// ===== 목록: keyword =====

	@Test
	@DisplayName("ROC-125: keyword는 상품명 또는 keywords 원소 중 하나라도 검색어를 포함하면 나오고, 대소문자를 구분하지 않으며 앞뒤 공백을 지운다")
	void listFiltersByKeywordPartialCaseInsensitive() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		UUID keywordsMatchSecond = product(categoryId).keywords("사과", "Fresh-" + token + "-Apple").insert();
		UUID keywordsMatchFirst = product(categoryId).keywords(token.toUpperCase(), "배").insert();
		UUID nameMatches = product(categoryId).name("유기농 " + token + " 사과").keywords("배").insert();
		product(categoryId).name("상관없는 상품").keywords("배").insert();
		product(categoryId).status("hidden").name(token).keywords(token).insert();

		MvcResult result = this.mvc
			.perform(asConsumer(get(PRODUCTS).param("keyword", "  " + token.toLowerCase() + "\t")))
			.andExpect(status().isOk())
			.andReturn();

		assertThat(ids(result)).containsExactlyInAnyOrder(keywordsMatchSecond.toString(),
				keywordsMatchFirst.toString(), nameMatches.toString());
	}

	@Test
	@DisplayName("ROC-125: 상품명만 일치, keywords만 일치, 둘 다 일치한 상품이 모두 나오고 둘 다 일치해도 한 번만 나온다")
	void listKeywordMatchesNameOrKeywordsWithoutDuplicates() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		UUID nameOnly = product(categoryId).name("국산 " + token.toUpperCase()).keywords("배").insert();
		UUID keywordsOnly = product(categoryId).name("다른 이름").keywords("사과", token.toLowerCase()).insert();
		UUID both = product(categoryId).name(token + " 세트").keywords(token, "x" + token + "y").insert();
		product(categoryId).name("다른 이름").keywords("배").insert();

		for (String keyword : List.of(token, token.toLowerCase(), token.toUpperCase())) {
			assertThat(ids(listByKeyword(keyword))).as("keyword=%s", keyword)
				.containsExactlyInAnyOrder(nameOnly.toString(), keywordsOnly.toString(), both.toString());
		}
	}

	@Test
	@DisplayName("keyword의 %·_·\\는 LIKE 특수문자가 아니라 글자 그대로 찾는다(keywords·상품명 모두)")
	void listKeywordEscapesLikeWildcards() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		UUID percent = product(categoryId).keywords(token + "100%").insert();
		product(categoryId).keywords(token + "1000").insert();
		UUID underscore = product(categoryId).keywords(token + "a_b").insert();
		product(categoryId).keywords(token + "axb").insert();
		UUID backslash = product(categoryId).keywords(token + "c\\d").insert();
		product(categoryId).keywords(token + "cd").insert();
		UUID namePercent = product(categoryId).name(token + "할인 50%").insert();
		product(categoryId).name(token + "할인 500").insert();
		UUID nameUnderscore = product(categoryId).name(token + "e_f").insert();
		product(categoryId).name(token + "exf").insert();

		assertThat(ids(listByKeyword(token + "100%"))).containsExactly(percent.toString());
		assertThat(ids(listByKeyword(token + "a_b"))).containsExactly(underscore.toString());
		assertThat(ids(listByKeyword(token + "c\\d"))).containsExactly(backslash.toString());
		assertThat(ids(listByKeyword(token + "할인 50%"))).containsExactly(namePercent.toString());
		assertThat(ids(listByKeyword(token + "e_f"))).containsExactly(nameUnderscore.toString());
	}

	@Test
	@DisplayName("ROC-125: keyword는 앞뒤 공백을 지운 뒤 코드 포인트 50자까지 받는다")
	void listAcceptsKeywordOf50CodePoints() throws Exception {
		int categoryId = insertCategory();
		// 이모지는 UTF-16으로 2글자라, String.length()로 세면 50자를 넘는다.
		String keyword = uniqueToken() + "😀".repeat(50 - 16);
		assertThat(keyword.codePointCount(0, keyword.length())).isEqualTo(50);
		UUID matches = product(categoryId).name("상품 " + keyword).insert();

		MvcResult result = this.mvc.perform(asConsumer(get(PRODUCTS).param("keyword", "   " + keyword + "   ")))
			.andExpect(status().isOk())
			.andReturn();

		assertThat(ids(result)).containsExactly(matches.toString());
	}

	@Test
	@DisplayName("ROC-125: 앞뒤 공백을 지운 keyword가 51자 이상이면 400 INVALID_INPUT이고 details.fields에 keyword가 있다")
	void listRejectsKeywordOver50CodePoints() throws Exception {
		String keyword = "가".repeat(51);

		MvcResult hangul = this.mvc.perform(asConsumer(get(PRODUCTS).param("keyword", keyword))).andReturn();
		MvcResult emoji = this.mvc.perform(asConsumer(get(PRODUCTS).param("keyword", "a" + "😀".repeat(50))))
			.andReturn();

		for (MvcResult result : List.of(hangul, emoji)) {
			assertInvalidFields(result, "keyword");
			assertThat(reasonsOf(result, "keyword")).containsExactly("검색어는 50자 이하로 입력해 주세요.");
		}
	}

	@Test
	@DisplayName("ROC-125: NUL 문자가 있으면서 51자 이상인 keyword는 NUL 오류 하나만 details.fields에 담는다")
	void listReportsOnlyNulErrorForLongKeywordWithNul() throws Exception {
		MvcResult result = this.mvc
			.perform(asConsumer(get(URI.create(PRODUCTS + "?keyword=" + "a".repeat(30) + "%00" + "b".repeat(30)))))
			.andReturn();

		assertInvalidFields(result, "keyword");
		assertThat(reasonsOf(result, "keyword")).containsExactly("검색어에 사용할 수 없는 문자가 있습니다.");
	}

	@Test
	@DisplayName("ROC-125: 51자 keyword 오류도 다른 파라미터 오류와 함께 모아 응답한다")
	void listReportsLongKeywordWithOtherInvalidFields() throws Exception {
		MvcResult result = this.mvc
			.perform(asConsumer(get(PRODUCTS).param("keyword", "a".repeat(51))
				.param("categoryId", "x")
				.param("cursor", "bad!")
				.param("size", "0")))
			.andReturn();

		assertInvalidFields(result, "categoryId", "keyword", "cursor", "size");
	}

	@Test
	@DisplayName("keyword가 공백뿐이면 필터를 쓰지 않는다")
	void listBlankKeywordIsIgnored() throws Exception {
		int categoryId = insertCategory();
		UUID first = product(categoryId).keywords("사과").insert();
		UUID second = product(categoryId).insert();

		MvcResult result = this.mvc
			.perform(asConsumer(
					get(PRODUCTS).param("categoryId", String.valueOf(categoryId)).param("keyword", "   ")))
			.andExpect(status().isOk())
			.andReturn();

		assertThat(ids(result)).containsExactlyInAnyOrder(first.toString(), second.toString());
	}

	@Test
	@DisplayName("categoryId와 keyword를 함께 주면 두 조건을 모두 만족하는 상품만 나온다")
	void listCombinesCategoryAndKeyword() throws Exception {
		int categoryId = insertCategory();
		int otherCategoryId = insertCategory();
		String token = uniqueToken();
		UUID both = product(categoryId).keywords(token).insert();
		product(categoryId).keywords("배").insert();
		product(otherCategoryId).keywords(token).insert();

		MvcResult result = this.mvc
			.perform(asConsumer(
					get(PRODUCTS).param("categoryId", String.valueOf(categoryId)).param("keyword", token)))
			.andExpect(status().isOk())
			.andReturn();

		assertThat(ids(result)).containsExactly(both.toString());
	}

	@Test
	@DisplayName("ROC-125: 상위 카테고리와 keyword를 함께 주면 하위 카테고리 상품 중 상품명·keywords가 일치하는 것만 나온다(AND)")
	void listCombinesCategoryTreeAndKeyword() throws Exception {
		CategoryTree tree = insertCategoryTree();
		String token = uniqueToken();
		UUID leafA1ByName = product(tree.leafA1()).name("맛있는 " + token).insert();
		UUID leafA2ByKeywords = product(tree.leafA2()).keywords(token.toLowerCase()).insert();
		product(tree.leafA1()).keywords("배").insert();
		UUID leafB1ByName = product(tree.leafB1()).name(token).insert();
		product(tree.otherLeaf()).name(token).keywords(token).insert();

		assertThat(listAllIds("categoryId=" + tree.middleA() + "&keyword=" + token))
			.containsExactlyInAnyOrder(leafA1ByName.toString(), leafA2ByKeywords.toString());
		assertThat(listAllIds("categoryId=" + tree.top() + "&keyword=" + token)).containsExactlyInAnyOrder(
				leafA1ByName.toString(), leafA2ByKeywords.toString(), leafB1ByName.toString());
	}

	@ParameterizedTest(name = "size={0}")
	@ValueSource(ints = { 1, 2, 3, 4 })
	@DisplayName("ROC-125: 상위 카테고리 + keyword 결과도 nextCursor를 따라가면 정렬대로 빠짐·중복 없이 끝까지 읽는다")
	void listPagesCategoryTreeAndKeywordWithoutGapsOrDuplicates(int size) throws Exception {
		CategoryTree tree = insertCategoryTree();
		String token = uniqueToken();
		Instant base = Instant.parse("2026-10-24T00:00:00.000001Z");
		UUID oldest = product(tree.leafA2()).name(token).listedAt(base).insert();
		UUID tieA = product(tree.leafA1()).keywords(token).listedAt(base.plusSeconds(60)).insert();
		UUID tieB = product(tree.leafB1()).name(token).keywords(token).listedAt(base.plusSeconds(60)).insert();
		UUID newest = product(tree.top()).name(token).listedAt(base.plusSeconds(120)).insert();
		product(tree.leafA1()).listedAt(base.plusSeconds(90)).insert();
		product(tree.otherLeaf()).name(token).listedAt(base.plusSeconds(90)).insert();
		product(tree.leafA1()).name(token).status("hidden").listedAt(base.plusSeconds(90)).insert();
		List<String> ties = new ArrayList<>(List.of(tieA.toString(), tieB.toString()));
		ties.sort(Comparator.reverseOrder());
		List<String> expected = new ArrayList<>();
		expected.add(newest.toString());
		expected.addAll(ties);
		expected.add(oldest.toString());

		List<String> ids = new ArrayList<>();
		String cursor = null;
		int pages = 0;
		do {
			MockHttpServletRequestBuilder request = get(PRODUCTS).param("categoryId", String.valueOf(tree.top()))
				.param("keyword", token)
				.param("size", String.valueOf(size));
			if (cursor != null) {
				request.param("cursor", cursor);
			}
			MvcResult result = this.mvc.perform(asConsumer(request)).andExpect(status().isOk()).andReturn();
			List<String> page = ids(result);
			assertThat(page).hasSizeLessThanOrEqualTo(size);
			ids.addAll(page);
			cursor = JsonPath.read(body(result), "$.nextCursor");
			pages++;
			assertThat(pages).isLessThanOrEqualTo(expected.size());
		}
		while (cursor != null);

		assertThat(ids).containsExactlyElementsOf(expected);
		assertThat(pages).isEqualTo((expected.size() + size - 1) / size);
	}

	@Test
	@DisplayName("ROC-125: hidden 상품과 승인 전 등록 건은 카테고리·keyword 어떤 조건으로도 나오지 않는다")
	void hiddenAndUnapprovedNeverAppearInSearch() throws Exception {
		CategoryTree tree = insertCategoryTree();
		String token = uniqueToken();
		UUID listed = product(tree.leafA1()).name(token).insert();
		String hiddenName = token + " 내린 상품";
		UUID hidden = product(tree.leafA1()).name(hiddenName).keywords(token).status("hidden").insert();
		String pendingName = token + " 심사 대기 상품";
		// 승인 전 등록 건 부분은 회귀 방지용이다. 지금은 승인 전 등록 건에 product 행이 없어 항상 통과한다.
		// 나중에 승인 전에 product 행을 만들거나 검색이 productRevision을 읽게 바뀌면 여기서 걸린다.
		UUID companyId = insertCompany("회사-" + UUID.randomUUID());
		insertUnapprovedDraft(companyId, tree.leafA1(), pendingName, token, "pending");
		insertUnapprovedDraft(companyId, tree.leafA2(), token + " 작성 중 상품", token, "draft");
		insertUnapprovedDraft(companyId, tree.leafB1(), token + " 반려 상품", token, "rejected");

		List<String> queries = List.of("", "categoryId=" + tree.top(), "categoryId=" + tree.middleA(),
				"categoryId=" + tree.leafA1(), "keyword=" + token, "categoryId=" + tree.top() + "&keyword=" + token,
				"categoryId=" + tree.leafA1() + "&keyword=" + token);
		for (String query : queries) {
			List<String> ids = listAllIds(query);
			assertThat(ids).as("query=%s", query).contains(listed.toString()).doesNotContain(hidden.toString());
		}
		MvcResult byKeyword = listByKeyword(token);
		assertThat(ids(byKeyword)).containsExactly(listed.toString());
		assertThat(body(byKeyword)).doesNotContain(hiddenName)
			.doesNotContain(pendingName)
			.doesNotContain("작성 중 상품")
			.doesNotContain("반려 상품");
	}

	// ===== 목록: 정렬·페이지네이션 =====

	@ParameterizedTest(name = "size={0}")
	@ValueSource(ints = { 1, 2, 5, 6 })
	@DisplayName("listedAt 내림차순, 같으면 id 내림차순이고 nextCursor를 따라가면 빠짐·중복 없이 끝까지 읽는다")
	void listSortsAndPagesWithCursor(int size) throws Exception {
		int categoryId = insertCategory();
		Instant base = Instant.parse("2026-10-20T01:02:03.123456Z");
		UUID oldest = product(categoryId).listedAt(base).insert();
		UUID middle = product(categoryId).listedAt(base.plusSeconds(60)).insert();
		UUID tieA = product(categoryId).listedAt(base.plusSeconds(120)).insert();
		UUID tieB = product(categoryId).listedAt(base.plusSeconds(120)).insert();
		UUID newest = product(categoryId).listedAt(base.plusSeconds(180)).insert();
		// PostgreSQL uuid 순서는 소문자 16진 문자열의 사전순과 같다.
		List<String> ties = new ArrayList<>(List.of(tieA.toString(), tieB.toString()));
		ties.sort(Comparator.reverseOrder());
		List<String> expected = new ArrayList<>();
		expected.add(newest.toString());
		expected.addAll(ties);
		expected.add(middle.toString());
		expected.add(oldest.toString());

		List<String> ids = new ArrayList<>();
		List<Integer> pageSizes = new ArrayList<>();
		String cursor = null;
		do {
			MockHttpServletRequestBuilder request = get(PRODUCTS).param("categoryId", String.valueOf(categoryId))
				.param("size", String.valueOf(size));
			if (cursor != null) {
				request.param("cursor", cursor);
			}
			MvcResult result = this.mvc.perform(asConsumer(request)).andExpect(status().isOk()).andReturn();
			List<String> page = ids(result);
			ids.addAll(page);
			pageSizes.add(page.size());
			cursor = JsonPath.read(body(result), "$.nextCursor");
			assertThat(pageSizes).hasSizeLessThanOrEqualTo(expected.size());
		}
		while (cursor != null);

		assertThat(ids).containsExactlyElementsOf(expected);
		// 마지막 페이지가 아니면 size만큼 채우고, 남은 상품이 size와 같아도 마지막 페이지에서 nextCursor는 null이다.
		int pages = (expected.size() + size - 1) / size;
		assertThat(pageSizes).hasSize(pages);
		assertThat(pageSizes.subList(0, pages - 1)).allMatch((pageSize) -> pageSize == size);
	}

	@Test
	@DisplayName("size를 주지 않으면 20개씩 준다")
	void listDefaultPageSizeIs20() throws Exception {
		int categoryId = insertCategory();
		for (int i = 0; i < 21; i++) {
			product(categoryId).insert();
		}

		MvcResult first = this.mvc.perform(asConsumer(get(PRODUCTS).param("categoryId", String.valueOf(categoryId))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items.length()").value(20))
			.andExpect(jsonPath("$.nextCursor").isString())
			.andReturn();
		String cursor = JsonPath.read(body(first), "$.nextCursor");

		this.mvc
			.perform(asConsumer(get(PRODUCTS).param("categoryId", String.valueOf(categoryId)).param("cursor", cursor)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items.length()").value(1))
			.andExpect(jsonPath("$.nextCursor").isEmpty());
	}

	@Test
	@DisplayName("size는 최대 100까지 받는다")
	void listAcceptsMaxPageSize() throws Exception {
		int categoryId = insertCategory();
		for (int i = 0; i < 101; i++) {
			product(categoryId).insert();
		}

		this.mvc
			.perform(asConsumer(get(PRODUCTS).param("categoryId", String.valueOf(categoryId)).param("size", "100")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items.length()").value(100))
			.andExpect(jsonPath("$.nextCursor").isString());
	}

	@Test
	@DisplayName("nextCursor는 마지막 항목의 {listedAt, id} JSON을 패딩 없는 base64url로 감싼 값이다")
	void nextCursorFormat() throws Exception {
		int categoryId = insertCategory();
		Instant listedAt = Instant.parse("2026-10-21T09:00:00.654321Z");
		product(categoryId).listedAt(listedAt.plusSeconds(1)).insert();
		UUID second = product(categoryId).listedAt(listedAt).insert();
		product(categoryId).listedAt(listedAt.minusSeconds(1)).insert();

		MvcResult result = this.mvc
			.perform(asConsumer(get(PRODUCTS).param("categoryId", String.valueOf(categoryId)).param("size", "2")))
			.andExpect(status().isOk())
			.andReturn();
		String cursor = JsonPath.read(body(result), "$.nextCursor");

		assertThat(cursor).matches("^[A-Za-z0-9_-]+$");
		String json = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
		assertThat((String) JsonPath.read(json, "$.listedAt")).isEqualTo("2026-10-21T09:00:00.654321Z");
		assertThat((String) JsonPath.read(json, "$.id")).isEqualTo(second.toString());
	}

	@Test
	@DisplayName("cursor는 keyword 필터와 함께 써도 이어서 읽는다")
	void cursorWorksWithKeyword() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		Instant base = Instant.parse("2026-10-22T00:00:00Z");
		UUID newer = product(categoryId).keywords(token).listedAt(base.plusSeconds(1)).insert();
		UUID older = product(categoryId).keywords(token).listedAt(base).insert();

		MvcResult first = this.mvc.perform(asConsumer(get(PRODUCTS).param("keyword", token).param("size", "1")))
			.andExpect(status().isOk())
			.andReturn();
		String cursor = JsonPath.read(body(first), "$.nextCursor");
		MvcResult second = this.mvc
			.perform(asConsumer(get(PRODUCTS).param("keyword", token).param("size", "1").param("cursor", cursor)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.nextCursor").isEmpty())
			.andReturn();

		assertThat(ids(first)).containsExactly(newer.toString());
		assertThat(ids(second)).containsExactly(older.toString());
	}

	// ===== 목록: 잘못된 파라미터 =====

	@ParameterizedTest(name = "size={0}")
	@ValueSource(strings = { "0", "101", "-1", "abc", "1.5", "1e1", "2147483648" })
	@DisplayName("size가 1~100 정수가 아니면 400 INVALID_INPUT이고 details.fields에 size가 있다")
	void listRejectsInvalidSize(String size) throws Exception {
		MvcResult result = this.mvc.perform(asConsumer(get(PRODUCTS).param("size", size))).andReturn();

		assertInvalidFields(result, "size");
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "not a cursor!", "%%%", "bm90LWpzb24", "e30", "bnVsbA", "W10",
			"{\"listedAt\":\"yesterday\",\"id\":\"8f14e45f-ceea-467f-a8f5-7b6c2f1c9a01\"}",
			"{\"listedAt\":\"2026-10-21T09:00:00Z\",\"id\":\"not-a-uuid\"}",
			"{\"listedAt\":\"2026-10-21T09:00:00Z\"}", "{\"id\":\"8f14e45f-ceea-467f-a8f5-7b6c2f1c9a01\"}",
			"{\"listedAt\":\"+10000-01-01T00:00:00Z\",\"id\":\"8f14e45f-ceea-467f-a8f5-7b6c2f1c9a01\"}",
			"{\"listedAt\":\"-0001-01-01T00:00:00Z\",\"id\":\"8f14e45f-ceea-467f-a8f5-7b6c2f1c9a01\"}",
			"{\"listedAt\":\"2026-10-21T09:00:00.123456789Z\",\"id\":\"8f14e45f-ceea-467f-a8f5-7b6c2f1c9a01\"}" })
	@DisplayName("해석할 수 없는 cursor는 400 INVALID_INPUT이고 details.fields에 cursor가 있다")
	void listRejectsInvalidCursor(String cursor) throws Exception {
		// JSON 모양 값은 base64url로 감싸 형식은 맞지만 내용이 틀린 커서를 만든다.
		String value = cursor.startsWith("{") ? Base64.getUrlEncoder()
			.withoutPadding()
			.encodeToString(cursor.getBytes(StandardCharsets.UTF_8)) : cursor;

		MvcResult result = this.mvc.perform(asConsumer(get(PRODUCTS).param("cursor", value))).andReturn();

		assertInvalidFields(result, "cursor");
	}

	@ParameterizedTest(name = "categoryId={0}")
	@ValueSource(strings = { "abc", "1.5", "2147483648", "1,2" })
	@DisplayName("categoryId가 정수가 아니면 400 INVALID_INPUT이고 details.fields에 categoryId가 있다")
	void listRejectsInvalidCategoryId(String categoryId) throws Exception {
		MvcResult result = this.mvc.perform(asConsumer(get(PRODUCTS).param("categoryId", categoryId))).andReturn();

		assertInvalidFields(result, "categoryId");
	}

	@Test
	@DisplayName("여러 파라미터가 틀리면 틀린 항목을 모두 details.fields에 담는다")
	void listReportsAllInvalidFields() throws Exception {
		MvcResult result = this.mvc
			.perform(asConsumer(get(PRODUCTS).param("categoryId", "x").param("cursor", "bad!").param("size", "0")))
			.andReturn();

		assertInvalidFields(result, "categoryId", "cursor", "size");
	}

	@ParameterizedTest(name = "keyword={0}")
	@ValueSource(strings = { "a%00b", "%00", "%20%00%20" })
	@DisplayName("keyword에 NUL 문자가 있으면 400 INVALID_INPUT이고 details.fields에 keyword가 있다")
	void listRejectsKeywordWithNul(String encodedKeyword) throws Exception {
		MvcResult result = this.mvc.perform(asConsumer(get(URI.create(PRODUCTS + "?keyword=" + encodedKeyword))))
			.andReturn();

		assertInvalidFields(result, "keyword");
	}

	@Test
	@DisplayName("keyword의 NUL 문자 오류도 다른 파라미터 오류와 함께 모아 응답한다")
	void listReportsNulKeywordWithOtherInvalidFields() throws Exception {
		MvcResult result = this.mvc
			.perform(asConsumer(get(URI.create(PRODUCTS + "?keyword=a%00b&categoryId=x&cursor=bad!&size=0"))))
			.andReturn();

		assertInvalidFields(result, "categoryId", "keyword", "cursor", "size");
	}

	@Test
	@DisplayName("빈 문자열 파라미터는 생략과 같다: size 기본 20, 처음부터, keyword 필터 없음(keywords가 빈 상품도 나옴)")
	void listTreatsEmptyParametersAsOmitted() throws Exception {
		int categoryId = insertCategory();
		Instant base = Instant.parse("2026-10-23T00:00:00Z");
		List<String> withKeywords = new ArrayList<>();
		for (int i = 1; i <= 20; i++) {
			withKeywords.add(product(categoryId).keywords("사과").listedAt(base.plusSeconds(i)).insert().toString());
		}
		// 가장 오래된 상품이라 두 번째 페이지에 나온다. keyword= 를 필터로 쓰면(ILIKE '%%') 빈 배열이라 빠진다.
		UUID withoutKeywords = product(categoryId).listedAt(base).insert();

		MvcResult first = this.mvc
			.perform(asConsumer(get(URI.create(PRODUCTS + "?categoryId=" + categoryId + "&keyword=&cursor=&size="))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items.length()").value(20))
			.andExpect(jsonPath("$.nextCursor").isString())
			.andReturn();
		String cursor = JsonPath.read(body(first), "$.nextCursor");
		MvcResult second = this.mvc
			.perform(asConsumer(
					get(URI.create(PRODUCTS + "?categoryId=" + categoryId + "&keyword=&size=&cursor=" + cursor))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.nextCursor").isEmpty())
			.andReturn();

		assertThat(ids(first)).containsExactlyInAnyOrderElementsOf(withKeywords);
		assertThat(ids(second)).containsExactly(withoutKeywords.toString());
	}

	// ===== 목록: 띄어쓰기·대소문자 무시(ROC-284) =====

	@Test
	@DisplayName("ROC-284: 검색어와 상품명·keywords의 띄어쓰기를 무시한다: '왕 교자'와 '왕교자'는 같은 결과다")
	void listIgnoresWhitespaceInKeywordAndProducts() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		UUID spaced = product(categoryId).name(token + " 왕 사탕").insert();
		UUID joined = product(categoryId).name(token + "왕사탕").insert();
		UUID byKeywords = product(categoryId).keywords("다른 " + token + " 왕 사 탕 맛").insert();
		UUID odd = product(categoryId).name(token + " 왕　사\t탕").insert();
		product(categoryId).name(token + "왕 감자").insert();

		for (String keyword : List.of(token + "왕사탕", token + " 왕 사탕", token.toUpperCase() + "왕\t사 탕", token + "왕사 탕")) {
			assertThat(listAllIds(categoryId, keyword)).as("keyword=%s", keyword)
				.containsExactlyInAnyOrder(spaced.toString(), joined.toString(), byKeywords.toString(),
						odd.toString());
		}
	}

	@Test
	@DisplayName("ROC-284: 왕 교자와 왕교자는 순서까지 같은 결과다(교자는 동의어 만두·딤섬도 함께 찾는다)")
	void listTreatsSpacedAndJoinedKeywordTheSame() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		Instant base = Instant.parse("2026-11-01T00:00:00Z");
		UUID first = product(categoryId).name(token + " 왕 교자").listedAt(base).insert();
		UUID second = product(categoryId).name(token + "왕교자 세트").listedAt(base.plusSeconds(1)).insert();
		UUID third = product(categoryId).name(token + "왕만두").listedAt(base.plusSeconds(2)).insert();

		List<String> joined = listAllIds(categoryId, token + "왕교자");
		List<String> spaced = listAllIds(categoryId, token + " 왕 교자");

		assertThat(joined).containsExactly(third.toString(), second.toString(), first.toString());
		assertThat(spaced).isEqualTo(joined);
	}

	@Test
	@DisplayName("ROC-284: 공백만 다르고 글자는 다른 검색어는 찾지 않는다(공백을 빼도 부분 일치다)")
	void listWhitespaceRemovalStillNeedsSubstring() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		product(categoryId).name(token + " 왕 사탕").insert();

		assertThat(listAllIds(categoryId, token + " 왕 사과")).isEmpty();
	}

	// ===== 목록: 동의어(ROC-284) =====

	@Test
	@DisplayName("ROC-284: 만두와 교자는 서로 찾는다(같은 묶음의 딤섬도, 상품명과 keywords 모두)")
	void listFindsSynonyms() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		UUID dumpling = product(categoryId).name(token + "만두").insert();
		UUID gyoza = product(categoryId).name(token + "교자").insert();
		UUID dimsum = product(categoryId).keywords(token + "딤섬").insert();
		product(categoryId).name(token + "감자칩").insert();
		List<String> all = List.of(dumpling.toString(), gyoza.toString(), dimsum.toString());

		for (String keyword : List.of("만두", "교자", "딤섬")) {
			assertThat(listAllIds(categoryId, token + keyword)).as("keyword=%s", token + keyword)
				.containsExactlyInAnyOrderElementsOf(all);
		}
	}

	@Test
	@DisplayName("ROC-284: 검색어 일부가 동의어 낱말이면 그 부분만 바꿔 찾는다(고기만두 -> 고기교자)")
	void listReplacesSynonymInsideKeyword() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		UUID meatGyoza = product(categoryId).name(token + "고기교자").insert();
		UUID meatDumpling = product(categoryId).name(token + "고기만두").insert();
		product(categoryId).name(token + "김치교자").insert();

		assertThat(listAllIds(categoryId, token + "고기만두"))
			.containsExactlyInAnyOrder(meatGyoza.toString(), meatDumpling.toString());
	}

	@Test
	@DisplayName("ROC-284: 동의어 결과도 정렬대로 nextCursor를 따라 빠짐·중복 없이 읽는다")
	void listPagesSynonymResults() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		Instant base = Instant.parse("2026-11-02T00:00:00Z");
		UUID oldest = product(categoryId).name(token + "교자").listedAt(base).insert();
		UUID middle = product(categoryId).name(token + "딤섬").listedAt(base.plusSeconds(1)).insert();
		UUID newest = product(categoryId).keywords(token + "만두").listedAt(base.plusSeconds(2)).insert();

		assertThat(pageThrough(categoryId, token + "만두", 1)).containsExactly(List.of(newest.toString()),
				List.of(middle.toString()), List.of(oldest.toString()));
		assertThat(pageThrough(categoryId, token + "만두", 2))
			.containsExactly(List.of(newest.toString(), middle.toString()), List.of(oldest.toString()));
	}

	@Test
	@DisplayName("ROC-284: 변형 수 상한을 넘기는 검색어도 200이다(같은 낱말이 20번 나와도 SQL이 커지지 않는다)")
	void listHandlesQueryWithManySynonymOccurrences() throws Exception {
		int categoryId = insertCategory();
		UUID matches = product(categoryId).name("만두".repeat(20)).insert();
		product(categoryId).name("교자".repeat(20)).insert();

		assertThat(listAllIds(categoryId, "만두".repeat(20))).contains(matches.toString());
	}

	@Test
	@DisplayName("ROC-284: 동의어에 없는 검색어는 넓혀지지 않는다(TC-SHOP-004 예시: 감자·옥수수·apple)")
	void listExampleKeywordsAreNotExpanded() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		UUID potato = product(categoryId).name(token + " QA 감자칩").insert();
		UUID corn = product(categoryId).name(token + " QA 옥수수칩").keywords("감자맛").insert();
		UUID apple = product(categoryId).name(token + " QA Apple 주스").insert();

		assertThat(listAllIds(null, "감자")).contains(potato.toString(), corn.toString()).doesNotContain(apple.toString());
		assertThat(listAllIds(null, "옥수수")).contains(corn.toString()).doesNotContain(potato.toString(), apple.toString());
		assertThat(listAllIds(null, "apple")).contains(apple.toString()).doesNotContain(potato.toString(), corn.toString());
	}

	// ===== 목록: 카테고리 이름(ROC-284) =====

	@Test
	@DisplayName("ROC-284: 세부 카테고리(depth 3) 이름 낱말이 검색어와 같거나 검색어로 끝나면 그 카테고리 상품만 나온다")
	void listMatchesLeafCategoryNameOnly() throws Exception {
		String token = uniqueToken();
		int leaf = insertLeafNamed(token + "/별미");
		int endsWithToken = insertLeafNamed("앞말" + token);
		int startsWithToken = insertLeafNamed(token + "뒷말");
		int other = insertCategory();
		UUID inLeaf = product(leaf).insert();
		UUID inEndsWith = product(endsWithToken).insert();
		UUID inStartsWith = product(startsWithToken).insert();
		UUID alsoByName = product(leaf).name(token + " 이름도 일치").insert();
		product(other).insert();

		// 낱말 전체 일치(leaf)와 낱말이 검색어로 끝남(endsWithToken)은 나오고, 낱말이 검색어로 시작할 뿐인 것은 나오지 않는다.
		assertThat(listAllIds(null, token.toLowerCase())).containsExactlyInAnyOrder(inLeaf.toString(),
				inEndsWith.toString(), alsoByName.toString());
		assertThat(listAllIds(null, token)).doesNotContain(inStartsWith.toString());
		// 같은 카테고리 이름의 다른 낱말(별미)로도 찾는다.
		assertThat(listAllIds(null, "별미")).contains(inLeaf.toString(), alsoByName.toString());
	}

	@Test
	@DisplayName("ROC-284: 상위 카테고리(depth 1·2) 이름이 일치해도 하위 카테고리 상품을 가져오지 않는다")
	void listCategoryNameMatchDoesNotPullDescendants() throws Exception {
		String token = uniqueToken();
		int top = insertCategoryNamed(null, 1, token + "/상위");
		int middle = insertCategoryNamed(top, 2, token + "/중간");
		int leaf = insertCategoryNamed(middle, 3, "하위-" + UUID.randomUUID());
		UUID inTop = product(top).insert();
		UUID inMiddle = product(middle).insert();
		UUID inLeaf = product(leaf).insert();

		assertThat(listAllIds(null, token.toLowerCase())).doesNotContain(inTop.toString(), inMiddle.toString(),
				inLeaf.toString());
		assertThat(listAllIds(null, "상위")).doesNotContain(inTop.toString(), inMiddle.toString(), inLeaf.toString());
	}

	@Test
	@DisplayName("ROC-284: 식품·기타·일반·세트 같은 일반어는 카테고리 이름 일치로 상품을 끌어오지 않는다")
	void listGenericWordsDoNotMatchCategoryNames() throws Exception {
		String token = uniqueToken();
		// 시드의 세부 카테고리 중 이름에 일반어가 들어 있는 것: 기타냉동/간편조리식품, 일반스낵, 기타과자, 과자/쿠키세트, 세트요리, 빙수/기타재료
		List<Integer> categories = List.of(categoryIdByCode("50001878"), categoryIdByCode("50022500"),
				categoryIdByCode("50022739"), categoryIdByCode("50022699"), categoryIdByCode("50014042"),
				categoryIdByCode("50022982"));
		List<String> ids = new ArrayList<>();
		for (int category : categories) {
			ids.add(product(category).name(token + " 맛있는 한 끼").insert().toString());
		}

		for (String generic : List.of("식품", "기타", "일반", "세트", "간편", "조리", "냉동", "재료", "요리")) {
			assertThat(listAllIds(null, generic)).as("keyword=%s", generic).doesNotContainAnyElementsOf(ids);
		}
		// 일반어가 낱말 끝에 붙은 더 구체적인 이름은 그대로 찾는다: 과자 -> 기타과자, 스낵 -> 일반스낵
		assertThat(listAllIds(null, "과자")).contains(ids.get(2), ids.get(3), ids.get(1));
		assertThat(listAllIds(null, "기타과자")).contains(ids.get(2));
	}

	@Test
	@DisplayName("ROC-284: 만두는 만두/딤섬 카테고리 상품을, 교자·딤섬 같은 동의어도 같은 카테고리 상품을 찾는다")
	void listMandooFindsDumplingCategory() throws Exception {
		int dumplingCategory = categoryIdByCode(CODE_DUMPLING);
		int pizzaCategory = categoryIdByCode(CODE_PIZZA);
		String token = uniqueToken();
		UUID inDumpling = product(dumplingCategory).name(token + " 고기 듬뿍").insert();
		UUID inPizza = product(pizzaCategory).name(token + " 치즈 듬뿍").insert();

		for (String keyword : List.of("만두", "교자", "딤섬", " 만 두 ")) {
			assertThat(listAllIds(null, keyword)).as("keyword=%s", keyword)
				.contains(inDumpling.toString())
				.doesNotContain(inPizza.toString());
		}
	}

	@Test
	@DisplayName("ROC-284: 라면은 봉지라면·컵라면 상품을 모두 찾는다(낱말이 라면으로 끝남). 중분류 라면/면류의 낱말(면류)로는 찾지 않는다")
	void listRamenFindsBothRamenCategories() throws Exception {
		int bagRamen = categoryIdByCode(CODE_BAG_RAMEN);
		int cupRamen = categoryIdByCode(CODE_CUP_RAMEN);
		int cookie = categoryIdByCode(CODE_COOKIE);
		String token = uniqueToken();
		UUID inBag = product(bagRamen).name(token + " 국물 얼큰").insert();
		UUID inCup = product(cupRamen).name(token + " 국물 담백").insert();
		UUID inCookie = product(cookie).name(token + " 국물 달콤").insert();

		for (String keyword : List.of("라면", "라멘")) {
			assertThat(listAllIds(null, keyword)).as("keyword=%s", keyword)
				.contains(inBag.toString(), inCup.toString())
				.doesNotContain(inCookie.toString());
		}
		// 라면/면류는 중분류(depth 2)라 이름으로는 찾지 않는다.
		assertThat(listAllIds(null, "면류")).doesNotContain(inBag.toString(), inCup.toString(), inCookie.toString());
		// 봉지라면은 봉지라면 카테고리만 찾는다.
		assertThat(listAllIds(null, "봉지라면")).contains(inBag.toString()).doesNotContain(inCup.toString(), inCookie.toString());
	}

	@Test
	@DisplayName("ROC-284: 검색어가 1글자면 카테고리 이름으로는 찾지 않는다('면'으로 면류 카테고리 상품 전체가 나오지 않는다)")
	void listOneCharacterKeywordDoesNotMatchCategoryNames() throws Exception {
		int bagRamen = categoryIdByCode(CODE_BAG_RAMEN);
		String token = uniqueToken();
		UUID inBag = product(bagRamen).name(token + " 국물 얼큰").insert();

		assertThat(listAllIds(null, "면")).doesNotContain(inBag.toString());
		assertThat(listAllIds(null, "라")).doesNotContain(inBag.toString());
		assertThat(listAllIds(null, "라면")).contains(inBag.toString());
	}

	@Test
	@DisplayName("ROC-284: categoryId와 함께 주면 카테고리 이름 일치도 그 카테고리 안에서만 나온다(AND)")
	void listCategoryNameMatchIsAndedWithCategoryId() throws Exception {
		int bagRamen = categoryIdByCode(CODE_BAG_RAMEN);
		int cupRamen = categoryIdByCode(CODE_CUP_RAMEN);
		int cookie = categoryIdByCode(CODE_COOKIE);
		int ramenGroup = categoryIdByCode(CODE_RAMEN_GROUP);
		String token = uniqueToken();
		UUID inBag = product(bagRamen).name(token + " 국물 얼큰").insert();
		UUID inCup = product(cupRamen).name(token + " 국물 담백").insert();

		assertThat(listAllIds(bagRamen, "라면")).contains(inBag.toString()).doesNotContain(inCup.toString());
		assertThat(listAllIds(ramenGroup, "라면")).contains(inBag.toString(), inCup.toString());
		assertThat(listAllIds(cookie, "라면")).doesNotContain(inBag.toString(), inCup.toString());
	}

	@Test
	@DisplayName("ROC-284: 카테고리 이름과 상품명이 모두 일치한 상품은 한 번만 나온다")
	void listCategoryNameAndNameMatchReturnsOnce() throws Exception {
		int dumplingCategory = categoryIdByCode(CODE_DUMPLING);
		String token = uniqueToken();
		UUID both = product(dumplingCategory).name(token + " 왕만두").keywords("만두", "교자").insert();

		assertThat(listAllIds(dumplingCategory, "만두")).containsOnlyOnce(both.toString());
		assertThat(listAllIds(null, "만두")).containsOnlyOnce(both.toString());
	}

	// ===== 목록: 오타 교정(ROC-284) =====

	@Test
	@DisplayName("ROC-284: 결과가 없으면 가장 가까운 낱말로 고쳐 다시 찾는다: 떡뽁이 -> 떡볶이")
	void listCorrectsTypoWhenNothingMatches() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		UUID byName = product(categoryId).name(token + " 매콤 떡볶이").insert();
		UUID byKeywords = product(categoryId).keywords("떡볶이").insert();
		product(categoryId).name(token + " 감자칩").insert();

		MvcResult result = listBy(categoryId, "떡뽁이");

		assertThat(ids(result)).containsExactlyInAnyOrder(byName.toString(), byKeywords.toString());
		// 응답 모양은 그대로다: 교정어를 넣지 않는다.
		assertThat(((Map<String, Object>) JsonPath.read(body(result), "$")).keySet()).containsExactlyInAnyOrder("items", "nextCursor");
	}

	@Test
	@DisplayName("ROC-284: 교정한 낱말에도 동의어와 카테고리 이름 일치가 적용된다(떡뽁이 -> 떡볶이 -> 떡볶기, 떡볶이 카테고리)")
	void listCorrectedKeywordAlsoUsesSynonymsAndCategoryNames() throws Exception {
		int topokkiCategory = categoryIdByCode(CODE_TOPOKKI);
		int pizzaCategory = categoryIdByCode(CODE_PIZZA);
		String token = uniqueToken();
		UUID byCategory = product(topokkiCategory).name(token + " 국물 매콤").insert();
		UUID bySynonym = product(pizzaCategory).name(token + " 떡볶기 밀키트").insert();
		UUID unrelated = product(pizzaCategory).name(token + " 치즈").insert();

		List<String> ids = listAllIds(null, "떡뽁이");

		assertThat(ids).contains(byCategory.toString(), bySynonym.toString()).doesNotContain(unrelated.toString());
	}

	@Test
	@DisplayName("ROC-284: 교정 결과도 nextCursor를 따라 2페이지 이후까지 같은 교정어로 이어진다")
	void listPagesCorrectedResultsWithCursor() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		Instant base = Instant.parse("2026-11-03T00:00:00Z");
		UUID oldest = product(categoryId).name(token + " 떡볶이").listedAt(base).insert();
		UUID middle = product(categoryId).keywords("떡볶이").listedAt(base.plusSeconds(1)).insert();
		UUID newest = product(categoryId).name(token + " 즉석 떡볶이").listedAt(base.plusSeconds(2)).insert();
		product(categoryId).name(token + " 감자칩").listedAt(base.plusSeconds(3)).insert();

		assertThat(pageThrough(categoryId, "떡뽁이", 1)).containsExactly(List.of(newest.toString()),
				List.of(middle.toString()), List.of(oldest.toString()));
		assertThat(pageThrough(categoryId, "떡뽁이", 2))
			.containsExactly(List.of(newest.toString(), middle.toString()), List.of(oldest.toString()));
	}

	@Test
	@DisplayName("ROC-284: 교정 없이 찾은 결과가 하나라도 있으면 교정하지 않는다(쿠끼는 쿠키로 고치지 않는다)")
	void listDoesNotCorrectWhenOriginalMatches() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		UUID typo = product(categoryId).name(token + "쿠끼").insert();
		product(categoryId).name(token + "쿠키").insert();

		assertThat(listAllIds(categoryId, token + "쿠끼")).containsExactly(typo.toString());
	}

	@Test
	@DisplayName("ROC-284: 다른 카테고리에 일치하는 상품이 있으면 이 카테고리에서 0건이어도 교정하지 않는다(진열 상품 전체 기준)")
	void listDoesNotCorrectWhenOriginalMatchesOutsideCategory() throws Exception {
		int categoryId = insertCategory();
		int otherCategoryId = insertCategory();
		String token = uniqueToken();
		product(otherCategoryId).name(token + "쿠끼").insert();
		product(categoryId).name(token + "쿠키").insert();

		assertThat(listAllIds(categoryId, token + "쿠끼")).isEmpty();
	}

	@Test
	@DisplayName("ROC-284: 커서가 끝나 빈 페이지가 와도 원래 검색어로 결과가 있었으면 교정하지 않는다")
	void listDoesNotCorrectOnEmptyLastPageOfOriginalMatches() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		Instant base = Instant.parse("2026-11-04T00:00:00Z");
		UUID typo = product(categoryId).name(token + "쿠끼").listedAt(base.plusSeconds(1)).insert();
		product(categoryId).name(token + "쿠키").listedAt(base).insert();
		String cursor = new ShoppingProductCursor(base.plusSeconds(1), typo).encode();

		// 원래 검색어 결과(typo)보다 뒤 페이지를 달라고 하면 원래 결과는 더 없다. 교정하면 token+쿠키가 나와 버린다.
		for (MockHttpServletRequestBuilder request : List.of(
				get(PRODUCTS).param("categoryId", String.valueOf(categoryId))
					.param("keyword", token + "쿠끼")
					.param("cursor", cursor),
				get(PRODUCTS).param("keyword", token + "쿠끼").param("cursor", cursor))) {
			MvcResult result = this.mvc.perform(asConsumer(request)).andExpect(status().isOk()).andReturn();

			assertThat(ids(result)).isEmpty();
		}
	}

	@Test
	@DisplayName("ROC-284: 가까운 낱말이 없으면 교정하지 않고 빈 목록과 nextCursor null이다(다른 데이터와 겹칠 수 없는 고유 검색어)")
	void listWithoutCandidateIsEmpty() throws Exception {
		int categoryId = insertCategory();
		product(categoryId).name("유기농 사과").insert();
		// UUID로 만든 검색어라 어느 상품명·카테고리·사전 낱말과도 거리가 멀다. 공유 DB의 다른 데이터에 기대지 않는다.
		String unique = "zq" + UUID.randomUUID().toString().replace("-", "");

		this.mvc.perform(asConsumer(get(PRODUCTS).param("keyword", unique)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items").isEmpty())
			.andExpect(jsonPath("$.nextCursor").isEmpty());
		assertThat(listAllIds(categoryId, unique)).isEmpty();
	}

	@Test
	@DisplayName("ROC-284: 가장 가까운 교정어에 결과가 없으면 다음 후보를 써서(최대 3개) 처음으로 결과가 있는 것을 돌려준다")
	void listTriesNextCorrectionCandidate() throws Exception {
		int categoryId = insertCategory();
		int otherCategoryId = insertCategory();
		String token = uniqueToken();
		// 검색어 …바나나쥬스: 낱말 …바나나주스는 거리 1(다른 카테고리), …바나나주슷은 거리 2(이 카테고리)
		UUID nearer = product(otherCategoryId).name(token + "바나나주스").insert();
		UUID farther = product(categoryId).name(token + "바나나주슷").insert();
		String query = token + "바나나쥬스";

		assertThat(listAllIds(categoryId, query)).containsExactly(farther.toString());
		assertThat(listAllIds(otherCategoryId, query)).containsExactly(nearer.toString());
		// 카테고리 없이는 가장 가까운 후보에서 결과가 나와 거기서 멈춘다.
		assertThat(listAllIds(null, query)).containsExactly(nearer.toString());
	}

	@Test
	@DisplayName("ROC-284: 검색어가 1글자면 가까운 낱말이 있어도 교정하지 않는다")
	void listDoesNotCorrectOneCharacterKeyword() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		product(categoryId).name(token + " 떡볶이").insert();

		assertThat(listAllIds(categoryId, "뽁")).isEmpty();
	}

	@Test
	@DisplayName("ROC-284: 교정은 진열 중인 상품 이름의 낱말만 쓴다(hidden 상품 이름으로는 고치지 않는다)")
	void listCorrectionIgnoresHiddenProductNames() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		product(categoryId).name(token + "햄스터볼").status("hidden").insert();

		// 검색어(…햄스터불)는 hidden 상품의 낱말(…햄스터볼)과 자모 1개 차이지만, 진열 중인 낱말이 아니라 고치지 않는다.
		assertThat(listAllIds(categoryId, token + "햄스터불")).isEmpty();

		UUID listed = product(categoryId).name(token + "햄스터볼").insert();

		assertThat(listAllIds(categoryId, token + "햄스터불")).containsExactly(listed.toString());
	}

	// ===== 상세 =====

	@Test
	@DisplayName("상세는 목록 항목 필드에 description을 더해 돌려준다")
	void detailReturnsListFieldsWithDescription() throws Exception {
		int categoryId = insertCategory();
		UUID productId = product(categoryId).name("유기농 사과").insert();

		this.mvc.perform(asConsumer(get(PRODUCTS + "/" + productId)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(8))
			.andExpect(jsonPath("$.id").value(productId.toString()))
			.andExpect(jsonPath("$.productType").value("existing"))
			.andExpect(jsonPath("$.categoryId").value(categoryId))
			.andExpect(jsonPath("$.name").value("유기농 사과"))
			.andExpect(jsonPath("$.price").value(3_500))
			.andExpect(jsonPath("$.unitLabel").value("500g"))
			.andExpect(jsonPath("$.description").value("상품 설명"))
			.andExpect(jsonPath("$.imageUrl").value(expectedImageUrl(productId)));
	}

	@Test
	@DisplayName("목록·상세의 imageUrl은 설정한 공개 주소 앞부분 + / + 대표 이미지 storageKey다")
	void imageUrlIsPublicBaseUrlPlusStorageKey() throws Exception {
		int categoryId = insertCategory();
		UUID productId = product(categoryId).insert();
		String storageKey = storageKeyOf(productId);

		this.mvc.perform(asConsumer(get(PRODUCTS).param("categoryId", String.valueOf(categoryId))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[0].imageUrl").value(IMAGE_BASE_URL + "/" + storageKey));
		this.mvc.perform(asConsumer(get(PRODUCTS + "/" + productId)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.imageUrl").value(IMAGE_BASE_URL + "/" + storageKey));
	}

	@Test
	@DisplayName("없는 상품이면 404 PRODUCT_NOT_FOUND다")
	void detailNotFound() throws Exception {
		MvcResult result = this.mvc.perform(asConsumer(get(PRODUCTS + "/" + UUID.randomUUID()))).andReturn();

		assertProductNotFound(result);
	}

	@Test
	@DisplayName("hidden 상품이면 404 PRODUCT_NOT_FOUND이고 상품 정보를 주지 않는다")
	void detailHiddenIsNotFound() throws Exception {
		int categoryId = insertCategory();
		String name = "내린 상품-" + UUID.randomUUID();
		UUID hidden = product(categoryId).name(name).status("hidden").insert();

		MvcResult result = this.mvc.perform(asConsumer(get(PRODUCTS + "/" + hidden))).andReturn();

		assertProductNotFound(result);
		assertThat(body(result)).doesNotContain(name).doesNotContain(hidden.toString());
	}

	@ParameterizedTest(name = "productId={0}")
	@ValueSource(strings = { "not-a-uuid", "123", "8f14e45f-ceea-467f-a8f5" })
	@DisplayName("productId가 UUID 형식이 아니면 404가 아니라 400 INVALID_INPUT이다")
	void detailRejectsMalformedProductId(String productId) throws Exception {
		MvcResult result = this.mvc.perform(asConsumer(get(PRODUCTS + "/" + productId))).andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(400);
		String body = body(result);
		assertThat((String) JsonPath.read(body, "$.error.code")).isEqualTo("INVALID_INPUT");
		assertThat((String) JsonPath.read(body, "$.error.requestId")).startsWith("req_");
	}

	// ===== 인증·역할 =====

	@Test
	@DisplayName("비회원(토큰 없음)이면 목록·상세 모두 401 UNAUTHORIZED다")
	void anonymousIsUnauthorized() throws Exception {
		int categoryId = insertCategory();
		UUID productId = product(categoryId).insert();

		assertUnauthorized(this.mvc.perform(get(PRODUCTS)).andReturn());
		assertUnauthorized(this.mvc.perform(get(PRODUCTS + "/" + productId)).andReturn());
	}

	@Test
	@DisplayName("잘못된 토큰이면 목록·상세 모두 401 UNAUTHORIZED다")
	void invalidTokenIsUnauthorized() throws Exception {
		int categoryId = insertCategory();
		UUID productId = product(categoryId).insert();

		assertUnauthorized(
				this.mvc.perform(get(PRODUCTS).header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt")).andReturn());
		assertUnauthorized(this.mvc
			.perform(get(PRODUCTS + "/" + productId).header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
			.andReturn());
	}

	@Test
	@DisplayName("운영자도 소비자와 같은 목록·상세를 받는다(hidden 상품은 운영자에게도 404)")
	void operatorSeesSameAsConsumer() throws Exception {
		int categoryId = insertCategory();
		UUID listed = product(categoryId).insert();
		UUID hidden = product(categoryId).status("hidden").insert();
		String listUrl = PRODUCTS + "?categoryId=" + categoryId;

		String consumerList = body(this.mvc.perform(asConsumer(get(listUrl))).andExpect(status().isOk()).andReturn());
		String operatorList = body(this.mvc.perform(as(get(listUrl), AccountRole.OPERATOR))
			.andExpect(status().isOk())
			.andReturn());
		String consumerDetail = body(this.mvc.perform(asConsumer(get(PRODUCTS + "/" + listed)))
			.andExpect(status().isOk())
			.andReturn());
		String operatorDetail = body(this.mvc.perform(as(get(PRODUCTS + "/" + listed), AccountRole.OPERATOR))
			.andExpect(status().isOk())
			.andReturn());

		assertThat(operatorList).isEqualTo(consumerList);
		assertThat((List<String>) JsonPath.read(operatorList, "$.items[*].id")).containsExactly(listed.toString());
		assertThat(operatorDetail).isEqualTo(consumerDetail);
		assertProductNotFound(this.mvc.perform(as(get(PRODUCTS + "/" + hidden), AccountRole.OPERATOR)).andReturn());
	}

	@Test
	@DisplayName("ROC-111: 기업 토큰으로 목록·상세를 부르면 403 FORBIDDEN이고 상품 정보를 주지 않는다")
	void companyIsForbidden() throws Exception {
		int categoryId = insertCategory();
		String name = "기업에게 안 보이는 상품-" + UUID.randomUUID();
		UUID productId = product(categoryId).name(name).insert();

		MvcResult list = this.mvc
			.perform(as(get(PRODUCTS).param("categoryId", String.valueOf(categoryId)), AccountRole.COMPANY))
			.andReturn();
		MvcResult detail = this.mvc.perform(as(get(PRODUCTS + "/" + productId), AccountRole.COMPANY)).andReturn();

		for (MvcResult result : List.of(list, detail)) {
			assertThat(result.getResponse().getStatus()).isEqualTo(403);
			String body = body(result);
			assertThat((String) JsonPath.read(body, "$.error.code")).isEqualTo("FORBIDDEN");
			assertThat((String) JsonPath.read(body, "$.error.requestId")).startsWith("req_");
			assertThat(body).doesNotContain("\"items\"").doesNotContain(productId.toString()).doesNotContain(name);
		}
	}

	// ===== 응답 필드: 기업 정보 없음 =====

	@Test
	@DisplayName("테스트 상품(upcoming)도 목록·상세 응답에 companyId와 회사명이 없다")
	void responsesHaveNoCompanyInformation() throws Exception {
		int categoryId = insertCategory();
		String companyName = "숨겨야할회사-" + UUID.randomUUID();
		UUID companyId = insertCompany(companyName);
		UUID productId = product(categoryId).company(companyId).name("테스트 상품").insert();

		MvcResult list = this.mvc.perform(asConsumer(get(PRODUCTS).param("categoryId", String.valueOf(categoryId))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(2))
			.andExpect(jsonPath("$.items.length()").value(1))
			.andExpect(jsonPath("$.items[0].length()").value(7))
			.andExpect(jsonPath("$.items[0].id").value(productId.toString()))
			.andExpect(jsonPath("$.items[0].productType").value("upcoming"))
			.andExpect(jsonPath("$.items[0].categoryId").value(categoryId))
			.andExpect(jsonPath("$.items[0].name").value("테스트 상품"))
			.andExpect(jsonPath("$.items[0].price").value(3_500))
			.andExpect(jsonPath("$.items[0].unitLabel").value("500g"))
			.andExpect(jsonPath("$.items[0].imageUrl").value(expectedImageUrl(productId)))
			.andReturn();
		MvcResult detail = this.mvc.perform(asConsumer(get(PRODUCTS + "/" + productId)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(8))
			.andExpect(jsonPath("$.productType").value("upcoming"))
			.andExpect(jsonPath("$.imageUrl").value(expectedImageUrl(productId)))
			.andReturn();

		for (MvcResult result : List.of(list, detail)) {
			assertThat(body(result)).doesNotContain("companyId")
				.doesNotContain("companyName")
				.doesNotContain(companyId.toString())
				.doesNotContain(companyName);
		}
	}

	// ===== 도우미 =====

	private static void assertUnauthorized(MvcResult result) throws Exception {
		assertThat(result.getResponse().getStatus()).isEqualTo(401);
		String body = body(result);
		assertThat((String) JsonPath.read(body, "$.error.code")).isEqualTo("UNAUTHORIZED");
		assertThat(body).doesNotContain("\"items\"");
	}

	private static void assertProductNotFound(MvcResult result) throws Exception {
		assertThat(result.getResponse().getStatus()).isEqualTo(404);
		String body = body(result);
		assertThat((String) JsonPath.read(body, "$.error.code")).isEqualTo("PRODUCT_NOT_FOUND");
		assertThat((String) JsonPath.read(body, "$.error.message")).isNotBlank();
		assertThat((String) JsonPath.read(body, "$.error.requestId")).startsWith("req_");
		assertThat((Map<?, ?>) JsonPath.read(body, "$.error.details")).isEmpty();
	}

	private static void assertInvalidFields(MvcResult result, String... fields) throws Exception {
		assertThat(result.getResponse().getStatus()).isEqualTo(400);
		String body = body(result);
		assertThat((String) JsonPath.read(body, "$.error.code")).isEqualTo("INVALID_INPUT");
		assertThat((String) JsonPath.read(body, "$.error.requestId")).startsWith("req_");
		List<String> actual = JsonPath.read(body, "$.error.details.fields[*].field");
		assertThat(actual).containsExactlyInAnyOrder(fields);
		List<String> reasons = JsonPath.read(body, "$.error.details.fields[*].reason");
		assertThat(reasons).allMatch((reason) -> !reason.isBlank());
	}

	/** details.fields 중 field가 이 이름인 항목의 reason들. */
	private static List<String> reasonsOf(MvcResult result, String field) throws Exception {
		return JsonPath.read(body(result), "$.error.details.fields[?(@.field == '" + field + "')].reason");
	}

	private MvcResult listByKeyword(String keyword) throws Exception {
		return this.mvc.perform(asConsumer(get(PRODUCTS).param("keyword", keyword)))
			.andExpect(status().isOk())
			.andReturn();
	}

	/** 다른 테스트의 키워드와 겹치지 않는 영문 검색어. 대소문자 검사를 위해 영문 대소문자를 섞는다. */
	private static String uniqueToken() {
		return "Kw" + UUID.randomUUID().toString().replace("-", "").substring(0, 12) + "Zq";
	}

	private static List<String> ids(MvcResult result) throws Exception {
		return JsonPath.read(body(result), "$.items[*].id");
	}

	private MockHttpServletRequestBuilder asConsumer(MockHttpServletRequestBuilder request) {
		return as(request, AccountRole.CONSUMER);
	}

	private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, AccountRole role) {
		return request.header(HttpHeaders.AUTHORIZATION,
				"Bearer " + this.tokens.issueAccessToken(UUID.randomUUID(), role));
	}

	/** 카테고리(없으면 전체)와 검색어로 목록 한 페이지(size 기본값)를 읽는다. */
	private MvcResult listBy(Integer categoryId, String keyword) throws Exception {
		MockHttpServletRequestBuilder request = get(PRODUCTS).param("keyword", keyword);
		if (categoryId != null) {
			request.param("categoryId", String.valueOf(categoryId));
		}
		return this.mvc.perform(asConsumer(request)).andExpect(status().isOk()).andReturn();
	}

	/** {@code categoryId}(없으면 전체)와 검색어로 nextCursor를 따라 마지막 페이지까지 읽은 상품 ID. */
	private List<String> listAllIds(Integer categoryId, String keyword) throws Exception {
		return pageThrough(categoryId, keyword, 100).stream().flatMap(List::stream).toList();
	}

	/** 페이지마다 나온 상품 ID. 마지막 페이지의 nextCursor가 null일 때까지 읽는다. */
	private List<List<String>> pageThrough(Integer categoryId, String keyword, int size) throws Exception {
		List<List<String>> pages = new ArrayList<>();
		String cursor = null;
		do {
			MockHttpServletRequestBuilder request = get(PRODUCTS).param("keyword", keyword)
				.param("size", String.valueOf(size));
			if (categoryId != null) {
				request.param("categoryId", String.valueOf(categoryId));
			}
			if (cursor != null) {
				request.param("cursor", cursor);
			}
			MvcResult result = this.mvc.perform(asConsumer(request)).andExpect(status().isOk()).andReturn();
			pages.add(ids(result));
			cursor = JsonPath.read(body(result), "$.nextCursor");
			assertThat(pages).hasSizeLessThan(10_000);
		}
		while (cursor != null);
		return pages;
	}

	/** 카테고리 시드(V12)의 카테고리 id. 시드가 id를 다르게 넣었을 수 있어 네이버 코드로 찾는다. */
	private int categoryIdByCode(String naverCategoryCode) {
		Integer id = this.jdbc.queryForObject("select id from category where \"naverCategoryCode\" = ?", Integer.class,
				naverCategoryCode);
		return id;
	}

	/** 새 대분류·중분류 아래에 이름이 {@code name}인 세부 카테고리(depth 3)를 넣는다. */
	private int insertLeafNamed(String name) {
		int top = insertCategory();
		int middle = insertCategory(top, 2);
		return insertCategoryNamed(middle, 3, name);
	}

	private int insertCategoryNamed(Integer parentCategoryId, int depth, String name) {
		Integer id = this.jdbc.queryForObject(
				"insert into category (\"parentCategoryId\", depth, name, \"naverCategoryCode\") values (?, ?, ?, 'T-' || gen_random_uuid()) returning id",
				Integer.class, parentCategoryId, depth, name);
		return id;
	}

	/**
	 * nextCursor를 따라 마지막 페이지까지 읽은 상품 ID. 다른 테스트가 넣은 상품도 함께 나온다.
	 * @param query {@code size}·{@code cursor}를 뺀 쿼리 문자열(예: {@code keyword=abc}). 없으면 빈 문자열
	 */
	private List<String> listAllIds(String query) throws Exception {
		List<String> ids = new ArrayList<>();
		String cursor = null;
		do {
			String url = PRODUCTS + "?size=100" + (query.isEmpty() ? "" : "&" + query)
					+ ((cursor != null) ? "&cursor=" + cursor : "");
			MvcResult result = this.mvc.perform(asConsumer(get(url))).andExpect(status().isOk()).andReturn();
			String body = body(result);
			ids.addAll(JsonPath.read(body, "$.items[*].id"));
			cursor = JsonPath.read(body, "$.nextCursor");
		}
		while (cursor != null);
		return ids;
	}

	/** 상품 대표 이미지의 storageKey(product.mainProductImageId → productImage). */
	private String storageKeyOf(UUID productId) {
		return this.jdbc.queryForObject("""
				select i."storageKey" from product p join "productImage" i on i.id = p."mainProductImageId"
				where p.id = ?""", String.class, productId);
	}

	private String expectedImageUrl(UUID productId) {
		return IMAGE_BASE_URL + "/" + storageKeyOf(productId);
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	/** 대분류(depth 1) 카테고리를 새로 넣는다. */
	private int insertCategory() {
		return insertCategory(null, 1);
	}

	private int insertCategory(Integer parentCategoryId, int depth) {
		Integer id = this.jdbc.queryForObject(
				"insert into category (\"parentCategoryId\", depth, name, \"naverCategoryCode\") values (?, ?, ?, 'T-' || gen_random_uuid()) returning id", Integer.class,
				parentCategoryId, depth, "카테고리-" + UUID.randomUUID());
		return id;
	}

	/**
	 * 대분류 하나 아래 중분류 A·B, A 아래 세부 A1·A2, B 아래 세부 B1을 넣는다. 비교용으로 다른 대분류의 세부 카테고리도 하나 넣는다.
	 */
	private CategoryTree insertCategoryTree() {
		int top = insertCategory();
		int middleA = insertCategory(top, 2);
		int middleB = insertCategory(top, 2);
		int otherTop = insertCategory();
		int otherMiddle = insertCategory(otherTop, 2);
		return new CategoryTree(top, middleA, middleB, insertCategory(middleA, 3), insertCategory(middleA, 3),
				insertCategory(middleB, 3), insertCategory(otherMiddle, 3));
	}

	private record CategoryTree(int top, int middleA, int middleB, int leafA1, int leafA2, int leafB1,
			int otherLeaf) {
	}

	/**
	 * 승인 전(draft·pending·rejected) 등록 건과 수정본. 진열 상품(product) 행은 승인 때만 생기므로 만들지 않는다.
	 */
	private void insertUnapprovedDraft(UUID companyId, int categoryId, String name, String keyword, String status) {
		UUID draftId = this.jdbc.queryForObject("""
				insert into "productDraft" ("companyId", "entryPath", status) values (?, 'direct', ?) returning id""",
				UUID.class, companyId, status);
		UUID revisionId = this.jdbc.queryForObject("""
				insert into "productRevision" ("productDraftId", "revisionNo", name, "categoryId", price,
				  "unitLabel", "keyFeatures", keywords, description, "mainProductImageId")
				values (?, 1, ?, ?, 3500, '500g', '특징', cast(? as text[]), '설명', ?) returning id""", UUID.class,
				draftId, name, categoryId, new String[] { keyword }, insertImage(companyId));
		this.jdbc.update("update \"productDraft\" set \"latestProductRevisionId\" = ? where id = ?", revisionId,
				draftId);
	}

	private UUID insertImage(UUID companyId) {
		return this.jdbc.queryForObject("""
				insert into "productImage" ("companyId", "imageType", "storageKey", "mimeType", "byteSize")
				values (?, ?, ?, 'image/png', 1) returning id""", UUID.class, companyId,
				(companyId != null) ? "upload" : "internal", "product-images/" + UUID.randomUUID() + ".png");
	}

	private UUID insertCompany(String name) {
		String bizRegNo = String.format("%010d", ThreadLocalRandom.current().nextLong(10_000_000_000L));
		return this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash")
				values (?, ?, ?, 'not-a-real-hash') returning id""", UUID.class, name, bizRegNo,
				"shop_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
	}

	private ProductFixture product(int categoryId) {
		return new ProductFixture(categoryId);
	}

	/**
	 * 진열 상품 한 행. 기본값은 기존 상품(existing, 기업 없음)·listed·지금 시각이다. {@link #company}를 주면 승인된 등록 건·수정본과
	 * 연결된 테스트 상품(upcoming)으로 넣는다.
	 */
	private final class ProductFixture {

		private final int categoryId;

		private String name = "상품-" + UUID.randomUUID();

		private int price = 3_500;

		private String unitLabel = "500g";

		private String description = "상품 설명";

		private String status = "listed";

		private Instant listedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);

		private String[] keywords = {};

		private UUID companyId;

		ProductFixture(int categoryId) {
			this.categoryId = categoryId;
		}

		ProductFixture name(String name) {
			this.name = name;
			return this;
		}

		ProductFixture status(String status) {
			this.status = status;
			return this;
		}

		ProductFixture listedAt(Instant listedAt) {
			this.listedAt = listedAt;
			return this;
		}

		ProductFixture keywords(String... keywords) {
			this.keywords = keywords;
			return this;
		}

		ProductFixture company(UUID companyId) {
			this.companyId = companyId;
			return this;
		}

		UUID insert() {
			JdbcTemplate jdbc = ShoppingProductApiTests.this.jdbc;
			UUID imageId = insertImage(this.companyId);
			UUID revisionId = null;
			UUID draftId = null;
			if (this.companyId != null) {
				draftId = jdbc.queryForObject("""
						insert into "productDraft" ("companyId", "entryPath") values (?, 'direct') returning id""",
						UUID.class, this.companyId);
				revisionId = jdbc.queryForObject("""
						insert into "productRevision" ("productDraftId", "revisionNo", name, "categoryId", price,
						  "unitLabel", "keyFeatures", keywords, description, "mainProductImageId")
						values (?, 1, ?, ?, ?, ?, ?, cast(? as text[]), ?, ?) returning id""", UUID.class, draftId,
						this.name, this.categoryId, this.price, this.unitLabel, this.description, this.keywords,
						this.description, imageId);
			}
			UUID productId = jdbc.queryForObject("""
					insert into product ("productType", "categoryId", "companyId", name, price, "unitLabel", description,
					  keywords, "mainProductImageId", "publishedProductRevisionId", status, "listedAt", "hiddenAt")
					values (?, ?, ?, ?, ?, ?, ?, cast(? as text[]), ?, ?, ?, ?,
					  case when cast(? as text) = 'hidden' then now() end)
					returning id""", UUID.class, (this.companyId != null) ? "upcoming" : "existing", this.categoryId,
					this.companyId, this.name, this.price, this.unitLabel, this.description, this.keywords, imageId,
					revisionId, this.status, Timestamp.from(this.listedAt), this.status);
			if (draftId != null) {
				jdbc.update("""
						update "productDraft" set status = 'approved', "latestProductRevisionId" = ?, "productId" = ?
						where id = ?""", revisionId, productId, draftId);
			}
			return productId;
		}

	}

}
