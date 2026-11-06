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
