package com.naeilmarket.rocket.worldcup.controller;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.security.AccountRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-287 월드컵 후보 조회 {@code GET /company/world-cup-candidates}(공통 ADR-070 제안, ADR
 * 2026-11-12-company-world-cup-api)를 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 *
 * <p>
 * TC 시나리오 없음: ROC-287 — 기업 월드컵 API. 기존 상품은 다른 테스트의 행과 섞이므로 이름 꼬리표(tag)를 검색어로,
 * 카테고리 필터 테스트(ROC-312)는 테스트마다 새로 만든 카테고리를 필터로 구분한다.
 *
 * <p>
 * TC 시나리오 없음: ROC-312 — 월드컵 후보 카테고리 필터.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CompanyWorldCupCandidateApiTests extends WorldCupApiTestBase {

	private static final String CANDIDATES = "/api/v1/company/world-cup-candidates";

	// ===== 권한 =====

	@Test
	@DisplayName("ROC-287: 토큰이 없으면 401 UNAUTHORIZED")
	void withoutTokenIsUnauthorized() throws Exception {
		assertError(this.mvc.perform(get(CANDIDATES + "?type=upcoming")).andReturn(), 401, "UNAUTHORIZED");
	}

	@ParameterizedTest(name = "{0} 토큰은 403 FORBIDDEN")
	@ValueSource(strings = { "CONSUMER", "OPERATOR" })
	@DisplayName("ROC-287: 기업이 아닌 계정은 403 FORBIDDEN이고 상품은 돌려주지 않는다")
	void nonCompanyIsForbidden(String role) throws Exception {
		Company company = company();
		UUID productId = upcoming(company, "후보-" + UUID.randomUUID(), 0);

		MvcResult result = this.mvc
			.perform(as(get(CANDIDATES + "?type=upcoming"), UUID.randomUUID(), AccountRole.valueOf(role)))
			.andReturn();

		assertError(result, 403, "FORBIDDEN");
		assertThat(body(result)).doesNotContain(productId.toString());
	}

	@Test
	@DisplayName("ROC-287: 정지된 기업은 403 ACCOUNT_SUSPENDED이고, 잘못된 type보다 먼저 확인한다")
	void suspendedCompanyIsForbidden() throws Exception {
		Company company = company();
		this.jdbc.update("update company set status = 'suspended' where id = ?", company.id());

		assertError(list(company.id(), "type=upcoming").andReturn(), 403, "ACCOUNT_SUSPENDED");
		assertError(list(company.id(), "type=nope").andReturn(), 403, "ACCOUNT_SUSPENDED");
	}

	@Test
	@DisplayName("ROC-287: 토큰의 기업 계정이 없으면 401 UNAUTHORIZED")
	void unknownCompanyIsUnauthorized() throws Exception {
		assertError(list(UUID.randomUUID(), "type=upcoming").andReturn(), 401, "UNAUTHORIZED");
	}

	// ===== 입력 검사 =====

	@ParameterizedTest(name = "query \"{0}\"")
	@ValueSource(strings = { "", "type=", "type=all", "type=UPCOMING", "keyword=abc" })
	@DisplayName("ROC-287: type은 필수이고 upcoming·existing만 받는다: 없거나 다른 값은 400 INVALID_INPUT(fields type)")
	void typeIsRequired(String query) throws Exception {
		MvcResult result = list(company().id(), query).andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactly("type");
	}

	@Test
	@DisplayName("ROC-287: 틀린 type·keyword·cursor·size는 모두 모아 details.fields로 알려 준다")
	void invalidParametersAreCollected() throws Exception {
		MvcResult result = list(company().id(), "type=x&keyword=" + "가".repeat(51) + "&cursor=!!&size=0").andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactlyInAnyOrder("type", "keyword", "cursor", "size");
	}

	@Test
	@DisplayName("ROC-287: keyword는 NUL 문자가 있으면 거부하고, 50자(코드 포인트)까지 받는다")
	void keywordLimits() throws Exception {
		Company company = company();

		MvcResult nul = list(company.id(), "type=upcoming&keyword=a\u0000b").andReturn();
		assertError(nul, 400, "INVALID_INPUT");
		assertThat(fieldNames(nul)).containsExactly("keyword");

		// 이모지는 UTF-16으로 2칸이라 UTF-16 길이로 세면 50자 한도를 넘는다.
		list(company.id(), "type=upcoming&keyword=" + "😀".repeat(50)).andExpect(status().isOk());
		assertError(list(company.id(), "type=upcoming&keyword=" + "😀".repeat(51)).andReturn(), 400, "INVALID_INPUT");
	}

	@ParameterizedTest(name = "size={0}")
	@ValueSource(strings = { "0", "101", "-1", "abc", "1.5" })
	@DisplayName("ROC-287: size가 1~100 정수가 아니면 400 INVALID_INPUT(fields size)")
	void invalidSize(String size) throws Exception {
		MvcResult result = list(company().id(), "type=upcoming&size=" + size).andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactly("size");
	}

	// ===== 범위: upcoming =====

	@Test
	@DisplayName("ROC-287: type=upcoming은 자사 진열 중 테스트 상품만 준다: 다른 기업·내린 상품·기존 상품은 나오지 않는다")
	void upcomingListsOnlyOwnListedTestProducts() throws Exception {
		Company mine = company();
		Company other = company();
		UUID older = upcoming(mine, "내 상품 A", 0);
		UUID newer = upcoming(mine, "내 상품 B", 1);
		UUID hidden = hiddenUpcoming(mine, "내린 상품");
		UUID othersProduct = upcoming(other, "남의 상품", 2);
		UUID existing = existing("기존 상품-" + UUID.randomUUID(), 3);

		List<String> mineIds = ids(listBody(mine.id(), "type=upcoming"));

		assertThat(mineIds).containsExactly(newer.toString(), older.toString());
		assertThat(mineIds).doesNotContain(hidden.toString(), othersProduct.toString(), existing.toString());
		assertThat(ids(listBody(other.id(), "type=upcoming"))).containsExactly(othersProduct.toString());
	}

	@Test
	@DisplayName("ROC-287: 후보가 없으면 200 { items: [], nextCursor: null }")
	void emptyList() throws Exception {
		String body = listBody(company().id(), "type=upcoming");

		assertThat((List<?>) JsonPath.read(body, "$.items")).isEmpty();
		assertThat((Map<String, Object>) JsonPath.read(body, "$")).containsOnlyKeys("items", "nextCursor")
			.containsEntry("nextCursor", null);
	}

	@Test
	@DisplayName("ROC-287·312: 항목은 id·name·price·unitLabel·imageUrl·productType·categoryId 일곱 필드이고 회사 정보는 없다")
	void itemFields() throws Exception {
		Company company = company();
		UUID productId = upcoming(company, "그래놀라바", 0);

		String body = listBody(company.id(), "type=upcoming");

		Map<String, Object> item = JsonPath.read(body, "$.items[0]");
		assertThat(item).containsOnlyKeys("id", "name", "price", "unitLabel", "imageUrl", "productType",
				"categoryId");
		assertThat(item).containsEntry("id", productId.toString())
			.containsEntry("name", "그래놀라바")
			.containsEntry("price", 3000)
			.containsEntry("unitLabel", "120g")
			.containsEntry("productType", "upcoming")
			.containsEntry("categoryId", company.categoryId());
		assertThat((String) item.get("imageUrl")).endsWith("/" + company.storageKey());
		assertThat(body).doesNotContain(company.id().toString());
	}

	// ===== 범위: existing =====

	@Test
	@DisplayName("ROC-287: type=existing은 진열 중인 기존 상품만 준다: 내린 기존 상품·테스트 상품은 나오지 않고 회사와 무관하다")
	void existingListsOnlyListedExistingProducts() throws Exception {
		String tag = tag();
		Company a = company();
		Company b = company();
		UUID existingOlder = existing("기존 과자 " + tag + " 1", 0);
		UUID existingNewer = existing("기존 과자 " + tag + " 2", 1);
		UUID hidden = hiddenExisting("기존 과자 " + tag + " 내림");
		UUID testProduct = upcoming(a, "기존 과자 " + tag + " 테스트", 2);

		List<String> forA = ids(listBody(a.id(), "type=existing&keyword=" + tag));
		List<String> forB = ids(listBody(b.id(), "type=existing&keyword=" + tag));

		assertThat(forA).containsExactly(existingNewer.toString(), existingOlder.toString());
		assertThat(forB).isEqualTo(forA);
		assertThat(forA).doesNotContain(hidden.toString(), testProduct.toString());
		Map<String, Object> item = JsonPath.read(listBody(a.id(), "type=existing&keyword=" + tag), "$.items[0]");
		assertThat(item).containsEntry("productType", "existing").containsEntry("price", 4500);
		assertThat((String) item.get("imageUrl")).endsWith("/" + existingStorageKey(existingNewer));
	}

	// ===== keyword =====

	@Test
	@DisplayName("ROC-287: keyword는 상품명 부분 일치이고 대소문자·띄어쓰기를 무시한다")
	void keywordMatchesNamePartially() throws Exception {
		Company company = company();
		String tag = tag();
		UUID dumpling = upcoming(company, "Wang 교자 만두 " + tag, 0);
		upcoming(company, "초코바 " + tag, 1);

		assertThat(ids(listBody(company.id(), "type=upcoming&keyword=" + "교자"))).containsExactly(
				dumpling.toString());
		assertThat(ids(listBody(company.id(), "type=upcoming&keyword=" + "WANG교자만두"))).containsExactly(
				dumpling.toString());
		assertThat(ids(listBody(company.id(), "type=upcoming&keyword=" + "  교 자  "))).containsExactly(
				dumpling.toString());
		assertThat(ids(listBody(company.id(), "type=upcoming&keyword=" + tag))).hasSize(2);
		assertThat(ids(listBody(company.id(), "type=upcoming&keyword=" + "없는이름"))).isEmpty();
	}

	@Test
	@DisplayName("ROC-287: keyword의 %·_·\\는 글자 그대로 찾고, 공백뿐인 keyword는 검색어가 없는 것과 같다")
	void keywordWildcardsAreLiteralAndBlankIsNoFilter() throws Exception {
		Company company = company();
		UUID plain = upcoming(company, "원두커피", 0);
		UUID percent = upcoming(company, "할인 100% 우유", 1);

		assertThat(ids(listBody(company.id(), "type=upcoming&keyword=%"))).containsExactly(percent.toString());
		assertThat(ids(listBody(company.id(), "type=upcoming&keyword=_"))).isEmpty();
		assertThat(ids(listBody(company.id(), "type=upcoming&keyword=\\"))).isEmpty();
		assertThat(ids(listBody(company.id(), "type=upcoming&keyword=  "))).containsExactly(percent.toString(),
				plain.toString());
		assertThat(ids(listBody(company.id(), "type=upcoming&keyword="))).hasSize(2);
	}

	// ===== categoryId (ROC-312) =====

	@Test
	@DisplayName("ROC-312: type=upcoming에 대분류를 주면 하위 모든 카테고리의 자사 상품만 나오고 다른 대분류·다른 기업 상품은 빠진다")
	void upcomingByTopCategoryIncludesAllDescendants() throws Exception {
		Company mine = company();
		Company other = company();
		CategoryTree tree = categoryTree();
		UUID inLeafA1 = upcoming(mine.inCategory(tree.leafA1()), "A1 상품", 0);
		UUID inLeafA2 = upcoming(mine.inCategory(tree.leafA2()), "A2 상품", 1);
		UUID inLeafB1 = upcoming(mine.inCategory(tree.leafB1()), "B1 상품", 2);
		UUID inOtherTop = upcoming(mine.inCategory(tree.otherLeaf()), "다른 대분류 상품", 3);
		UUID othersInLeafA1 = upcoming(other.inCategory(tree.leafA1()), "남의 A1 상품", 4);
		UUID hiddenInLeafA1 = hiddenUpcoming(mine.inCategory(tree.leafA1()), "내린 A1 상품");
		UUID existingInLeafA1 = existingIn(tree.leafA1(), "기존 A1 상품", 5);

		List<String> ids = ids(listBody(mine.id(), "type=upcoming&categoryId=" + tree.top()));

		assertThat(ids).containsExactly(inLeafB1.toString(), inLeafA2.toString(), inLeafA1.toString());
		assertThat(ids).doesNotContain(inOtherTop.toString(), othersInLeafA1.toString(), hiddenInLeafA1.toString(),
				existingInLeafA1.toString());
	}

	@Test
	@DisplayName("ROC-312: type=existing에 대분류를 주면 하위 모든 카테고리의 진열 중 기존 상품만 나온다")
	void existingByTopCategoryIncludesAllDescendants() throws Exception {
		Company company = company();
		CategoryTree tree = categoryTree();
		UUID inLeafA1 = existingIn(tree.leafA1(), "기존 A1", 0);
		UUID inLeafB1 = existingIn(tree.leafB1(), "기존 B1", 1);
		UUID inOtherTop = existingIn(tree.otherLeaf(), "기존 다른 대분류", 2);
		UUID upcomingInLeafA1 = upcoming(company.inCategory(tree.leafA1()), "내 A1 테스트 상품", 3);

		List<String> ids = ids(listBody(company.id(), "type=existing&categoryId=" + tree.top()));

		assertThat(ids).containsExactly(inLeafB1.toString(), inLeafA1.toString());
		assertThat(ids).doesNotContain(inOtherTop.toString(), upcomingInLeafA1.toString());
	}

	@Test
	@DisplayName("ROC-312: 중분류를 주면 그 아래 세부 카테고리 상품만 나오고 다른 중분류는 섞이지 않는다(upcoming·existing 각각)")
	void middleCategoryIncludesOnlyItsLeaves() throws Exception {
		Company company = company();
		CategoryTree tree = categoryTree();
		UUID upcomingA1 = upcoming(company.inCategory(tree.leafA1()), "내 A1", 0);
		UUID upcomingA2 = upcoming(company.inCategory(tree.leafA2()), "내 A2", 1);
		UUID upcomingB1 = upcoming(company.inCategory(tree.leafB1()), "내 B1", 2);
		UUID existingA1 = existingIn(tree.leafA1(), "기존 A1", 0);
		UUID existingB1 = existingIn(tree.leafB1(), "기존 B1", 1);

		assertThat(ids(listBody(company.id(), "type=upcoming&categoryId=" + tree.middleA())))
			.containsExactly(upcomingA2.toString(), upcomingA1.toString());
		assertThat(ids(listBody(company.id(), "type=upcoming&categoryId=" + tree.middleB())))
			.containsExactly(upcomingB1.toString());
		assertThat(ids(listBody(company.id(), "type=existing&categoryId=" + tree.middleA())))
			.containsExactly(existingA1.toString());
		assertThat(ids(listBody(company.id(), "type=existing&categoryId=" + tree.middleB())))
			.containsExactly(existingB1.toString());
	}

	@Test
	@DisplayName("ROC-312: 세부 카테고리를 주면 그 카테고리 상품만 나오고, 상품이 달린 상위 카테고리는 자기 상품도 포함한다")
	void leafCategoryAndCategoryWithOwnProducts() throws Exception {
		Company company = company();
		CategoryTree tree = categoryTree();
		UUID onMiddle = upcoming(company.inCategory(tree.middleA()), "중분류에 직접 단 상품", 0);
		UUID inLeafA1 = upcoming(company.inCategory(tree.leafA1()), "A1 상품", 1);
		upcoming(company.inCategory(tree.leafA2()), "A2 상품", 2);

		assertThat(ids(listBody(company.id(), "type=upcoming&categoryId=" + tree.leafA1())))
			.containsExactly(inLeafA1.toString());
		assertThat(ids(listBody(company.id(), "type=upcoming&categoryId=" + tree.middleA()))).hasSize(3)
			.contains(onMiddle.toString(), inLeafA1.toString());
	}

	@Test
	@DisplayName("ROC-312: categoryId와 keyword는 AND로 걸린다")
	void categoryIdAndKeywordAreCombined() throws Exception {
		Company company = company();
		CategoryTree tree = categoryTree();
		String tag = tag();
		UUID matchBoth = upcoming(company.inCategory(tree.leafA1()), "교자 " + tag, 0);
		upcoming(company.inCategory(tree.leafA1()), "초코바 " + tag, 1);
		upcoming(company.inCategory(tree.leafB1()), "교자 " + tag + " 다른 카테고리", 2);
		UUID existingBoth = existingIn(tree.leafA1(), "기존 교자 " + tag, 0);
		existingIn(tree.leafA1(), "기존 초코바 " + tag, 1);

		assertThat(ids(listBody(company.id(), "type=upcoming&categoryId=" + tree.top() + "&keyword=교자")))
			.hasSize(2);
		assertThat(ids(listBody(company.id(), "type=upcoming&categoryId=" + tree.middleA() + "&keyword=교자")))
			.containsExactly(matchBoth.toString());
		assertThat(ids(listBody(company.id(), "type=existing&categoryId=" + tree.middleA() + "&keyword=교자")))
			.containsExactly(existingBoth.toString());
		assertThat(ids(listBody(company.id(), "type=upcoming&categoryId=" + tree.middleB() + "&keyword=초코바")))
			.isEmpty();
	}

	@ParameterizedTest(name = "categoryId={0}")
	@ValueSource(strings = { "2147483647", "0", "-1" })
	@DisplayName("ROC-312: 없는 카테고리 id는 400이 아니라 빈 목록 200이다(장보기 GET /products와 같다)")
	void unknownCategoryIsEmpty(String categoryId) throws Exception {
		Company company = company();
		upcoming(company, "자사 상품", 0);
		existingIn(company.categoryId(), "기존 상품", 0);

		for (String type : List.of("upcoming", "existing")) {
			String body = listBody(company.id(), "type=" + type + "&categoryId=" + categoryId);

			assertThat((List<?>) JsonPath.read(body, "$.items")).as(type).isEmpty();
			assertThat(JsonPath.<Object>read(body, "$.nextCursor")).as(type).isNull();
		}
	}

	@Test
	@DisplayName("ROC-312: 상품이 없는 카테고리는 빈 목록 200이다")
	void emptyCategoryIsEmpty() throws Exception {
		Company company = company();
		upcoming(company, "자사 상품", 0);

		String body = listBody(company.id(), "type=upcoming&categoryId=" + categoryTree().top());

		assertThat((List<?>) JsonPath.read(body, "$.items")).isEmpty();
	}

	@ParameterizedTest(name = "categoryId=\"{0}\"")
	@ValueSource(strings = { "abc", "1.5", "1e3", "2147483648", "-2147483649", "0x10", "12a" })
	@DisplayName("ROC-312: categoryId가 int 범위 정수가 아니면 400 INVALID_INPUT(fields categoryId)")
	void invalidCategoryId(String categoryId) throws Exception {
		MvcResult result = list(company().id(), "type=upcoming&categoryId=" + categoryId).andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactly("categoryId");
	}

	/**
	 * 장보기 {@code GET /products}와 같은 규칙을 유지하려고 지금 동작을 그대로 고정한다. 두 서비스 모두 앞뒤 공백을 지운 값을
	 * {@code Integer.parseInt}로 읽으므로 {@code +}로 시작하는 부호와 전각 숫자(유니코드 10진 숫자)도 정수로 받아 400이 아니다. 이 동작을
	 * 바꾸려면 장보기와 함께 바꾼다.
	 */
	@ParameterizedTest(name = "categoryId={0}")
	@ValueSource(strings = { "plus", "fullWidth" })
	@DisplayName("ROC-312: 장보기와 같음 — + 부호와 전각 숫자도 Integer.parseInt로 읽혀 400이 아니고 같은 카테고리 결과다")
	void signedAndFullWidthCategoryIdAreParsedLikeShopping(String form) throws Exception {
		Company company = company();
		CategoryTree tree = categoryTree();
		UUID inLeafA1 = upcoming(company.inCategory(tree.leafA1()), "A1 상품", 0);
		upcoming(company.inCategory(tree.leafB1()), "B1 상품", 1);
		String value = "fullWidth".equals(form) ? toFullWidth(tree.leafA1()) : "+" + tree.leafA1();

		assertThat(ids(listBody(company.id(), "type=upcoming&categoryId=" + value)))
			.containsExactly(inLeafA1.toString());
	}

	private static String toFullWidth(int number) {
		StringBuilder fullWidth = new StringBuilder();
		for (char digit : String.valueOf(number).toCharArray()) {
			fullWidth.append((char) ('０' + (digit - '0')));
		}
		return fullWidth.toString();
	}

	@Test
	@DisplayName("ROC-312: 응답 항목의 categoryId는 필터 값이 아니라 각 상품의 세부 카테고리 id다(upcoming·existing)")
	void responseCategoryIdIsEachProductsOwnCategory() throws Exception {
		Company company = company();
		CategoryTree tree = categoryTree();
		UUID upcomingA1 = upcoming(company.inCategory(tree.leafA1()), "내 A1", 0);
		UUID upcomingB1 = upcoming(company.inCategory(tree.leafB1()), "내 B1", 1);
		UUID existingA2 = existingIn(tree.leafA2(), "기존 A2", 0);
		UUID existingB1 = existingIn(tree.leafB1(), "기존 B1", 1);

		// 대분류로 걸러도 항목의 categoryId는 대분류가 아니라 상품이 달린 세부 카테고리다.
		assertThat(categoryIdsById(listBody(company.id(), "type=upcoming&categoryId=" + tree.top())))
			.containsOnly(Map.entry(upcomingA1.toString(), tree.leafA1()),
					Map.entry(upcomingB1.toString(), tree.leafB1()));
		assertThat(categoryIdsById(listBody(company.id(), "type=existing&categoryId=" + tree.top())))
			.containsOnly(Map.entry(existingA2.toString(), tree.leafA2()),
					Map.entry(existingB1.toString(), tree.leafB1()));
		// 중분류로 걸러도 마찬가지다.
		assertThat(categoryIdsById(listBody(company.id(), "type=existing&categoryId=" + tree.middleA())))
			.containsOnly(Map.entry(existingA2.toString(), tree.leafA2()));
	}

	private static Map<String, Integer> categoryIdsById(String body) {
		List<String> ids = ids(body);
		List<Integer> categoryIds = JsonPath.read(body, "$.items[*].categoryId");
		Map<String, Integer> byId = new LinkedHashMap<>();
		for (int i = 0; i < ids.size(); i++) {
			byId.put(ids.get(i), categoryIds.get(i));
		}
		return byId;
	}

	@Test
	@DisplayName("ROC-312: 빈 categoryId·공백뿐인 categoryId는 생략과 같고, 앞뒤 공백은 지운다")
	void blankCategoryIdIsNoFilterAndIsStripped() throws Exception {
		Company company = company();
		CategoryTree tree = categoryTree();
		UUID inLeafA1 = upcoming(company.inCategory(tree.leafA1()), "A1 상품", 0);
		UUID inLeafB1 = upcoming(company.inCategory(tree.leafB1()), "B1 상품", 1);
		List<String> all = ids(listBody(company.id(), "type=upcoming"));
		assertThat(all).containsExactly(inLeafB1.toString(), inLeafA1.toString());

		assertThat(ids(listBody(company.id(), "type=upcoming&categoryId="))).isEqualTo(all);
		assertThat(ids(listBody(company.id(), "type=upcoming&categoryId=   "))).isEqualTo(all);
		assertThat(ids(listBody(company.id(), "type=upcoming&categoryId= " + tree.leafA1() + " ")))
			.containsExactly(inLeafA1.toString());
	}

	@Test
	@DisplayName("ROC-312: categoryId를 안 주면 기존과 같이 카테고리와 상관없이 모두 나온다")
	void withoutCategoryIdNothingChanges() throws Exception {
		Company company = company();
		CategoryTree tree = categoryTree();
		UUID inLeaf = upcoming(company.inCategory(tree.leafA1()), "A1 상품", 0);
		UUID inOwnCategory = upcoming(company, "회사 카테고리 상품", 1);
		UUID inOtherTop = upcoming(company.inCategory(tree.otherLeaf()), "다른 대분류 상품", 2);

		assertThat(ids(listBody(company.id(), "type=upcoming"))).containsExactly(inOtherTop.toString(),
				inOwnCategory.toString(), inLeaf.toString());
	}

	@Test
	@DisplayName("ROC-312: 틀린 categoryId는 다른 틀린 파라미터와 함께 details.fields에 모인다")
	void invalidCategoryIdIsCollectedWithOthers() throws Exception {
		MvcResult result = list(company().id(), "type=x&categoryId=abc&keyword=" + "가".repeat(51) + "&cursor=!!&size=0")
			.andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactlyInAnyOrder("type", "categoryId", "keyword", "cursor", "size");
	}

	@Test
	@DisplayName("ROC-312: 틀린 categoryId보다 기업 상태 확인이 먼저다(정지 기업 403, 기업 계정 없음 401)")
	void companyStateComesBeforeCategoryIdValidation() throws Exception {
		Company company = company();
		this.jdbc.update("update company set status = 'suspended' where id = ?", company.id());

		assertError(list(company.id(), "type=upcoming&categoryId=abc").andReturn(), 403, "ACCOUNT_SUSPENDED");
		assertError(list(UUID.randomUUID(), "type=upcoming&categoryId=abc").andReturn(), 401, "UNAUTHORIZED");
	}

	@Test
	@DisplayName("ROC-312: categoryId를 주고도 커서로 이어 읽고, 같은 listedAt이면 id 내림차순이며 빠지거나 겹치지 않는다")
	void paginatesWithCategoryId() throws Exception {
		Company company = company();
		CategoryTree tree = categoryTree();
		// 두 카테고리에 번갈아 넣고, 앞 둘은 listedAt을 같게 해 id 정렬까지 확인한다.
		record Created(String id, int seconds) {
		}
		List<Created> created = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			int category = (i % 2 == 0) ? tree.leafA1() : tree.leafB1();
			int seconds = Math.max(i - 1, 0);
			created.add(new Created(upcoming(company.inCategory(category), "페이지 " + i, seconds).toString(), seconds));
		}
		upcoming(company.inCategory(tree.otherLeaf()), "다른 대분류 상품", 10);
		// PostgreSQL uuid는 바이트 순서로 비교하므로 소문자 16진 문자열 비교와 같다(UUID.compareTo와 다르다).
		List<String> expected = created.stream()
			.sorted(Comparator.comparingInt(Created::seconds).thenComparing(Created::id).reversed())
			.map(Created::id)
			.toList();

		List<String> collected = new ArrayList<>();
		String cursor = null;
		int pages = 0;
		do {
			String query = "type=upcoming&categoryId=" + tree.top() + "&size=2"
					+ ((cursor != null) ? "&cursor=" + cursor : "");
			String body = listBody(company.id(), query);
			collected.addAll(ids(body));
			cursor = JsonPath.read(body, "$.nextCursor");
			pages++;
		}
		while (cursor != null);

		assertThat(collected).isEqualTo(expected);
		assertThat(pages).isEqualTo(3);
	}

	// ===== 정렬·커서 =====

	@Test
	@DisplayName("ROC-287: listedAt·id 내림차순 keyset 커서로 이어 읽고 마지막 페이지의 nextCursor는 null이다")
	void paginatesWithCursor() throws Exception {
		Company company = company();
		List<UUID> created = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			created.add(upcoming(company, "상품 " + i, i));
		}
		List<String> expected = created.reversed().stream().map(UUID::toString).toList();

		List<String> collected = new ArrayList<>();
		String cursor = null;
		int pages = 0;
		do {
			String query = "type=upcoming&size=2" + ((cursor != null) ? "&cursor=" + cursor : "");
			String body = listBody(company.id(), query);
			collected.addAll(ids(body));
			cursor = JsonPath.read(body, "$.nextCursor");
			pages++;
		}
		while (cursor != null);

		assertThat(collected).isEqualTo(expected);
		assertThat(pages).isEqualTo(3);
	}

	@Test
	@DisplayName("ROC-287: 같은 listedAt이면 id 내림차순이고, 페이지 경계에서 빠지거나 겹치지 않는다")
	void sameListedAtOrdersByIdDescending() throws Exception {
		Company company = company();
		List<String> expected = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			expected.add(upcoming(company, "같은 시각 " + i, 0).toString());
		}
		expected.sort(Comparator.reverseOrder());

		String first = listBody(company.id(), "type=upcoming&size=3");
		String second = listBody(company.id(),
				"type=upcoming&size=3&cursor=" + JsonPath.<String>read(first, "$.nextCursor"));

		List<String> all = new ArrayList<>(ids(first));
		all.addAll(ids(second));
		assertThat(all).isEqualTo(expected);
		assertThat(JsonPath.<Object>read(second, "$.nextCursor")).isNull();
	}

	@Test
	@DisplayName("ROC-287: 해석할 수 없는 cursor는 400 INVALID_INPUT(fields cursor)")
	void invalidCursor() throws Exception {
		MvcResult result = list(company().id(), "type=upcoming&cursor=not-a-cursor").andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactly("cursor");
	}

	// ===== 도우미 =====

	private ResultActions list(UUID companyId, String query) throws Exception {
		// 값을 인코딩 없이 그대로 파라미터로 넣는다(%·NUL·공백이 들어간 검색어를 그대로 보내려고).
		MockHttpServletRequestBuilder request = get(CANDIDATES);
		if (!query.isEmpty()) {
			for (String pair : query.split("&")) {
				int separator = pair.indexOf('=');
				request.param(pair.substring(0, separator), pair.substring(separator + 1));
			}
		}
		return this.mvc.perform(as(request, companyId, AccountRole.COMPANY));
	}

	private String listBody(UUID companyId, String query) throws Exception {
		return body(list(companyId, query).andExpect(status().isOk()).andReturn());
	}

	private static String tag() {
		return "tag" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
	}

}
