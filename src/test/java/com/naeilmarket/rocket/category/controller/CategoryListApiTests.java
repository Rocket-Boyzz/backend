package com.naeilmarket.rocket.category.controller;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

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

/**
 * ROC-173 카테고리 목록 API({@code GET /api/v1/categories}, API 명세서 §5, ADR 2026-11-03-category-list-api)를
 * PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 *
 * <p>
 * 응답은 표 전체라 다른 테스트가 넣은 카테고리가 섞이면 정렬·빈 표를 확인할 수 없다. 그래서 이 클래스만 쓰는 속성을 줘서 테스트
 * 컨텍스트(와 PostgreSQL 컨테이너)를 따로 만들고, 테스트마다 카테고리 표를 비운다. 이 DB에는 카테고리를 참조하는 행이 없어서
 * 지울 수 있다.
 */
@SpringBootTest(properties = "rocket.test.isolated-db=CategoryListApiTests")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CategoryListApiTests {

	private static final String CATEGORIES = "/api/v1/categories";

	private static final List<String> ITEM_FIELDS = List.of("id", "parentCategoryId", "depth", "name", "isOpen",
			"sortOrder", "naverCategoryCode", "amountUnit");

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@BeforeEach
	void clearCategories() {
		// 부모 참조(FK)는 문장이 끝날 때 확인하므로 한 문장으로 모두 지울 수 있다.
		this.jdbc.update("delete from category");
	}

	@Test
	@DisplayName("ROC-173: 3단계 카테고리 전체를 depth → sortOrder → id 순서의 평평한 목록으로 주고, 항목 필드는 여덟 개다(ROC-180 amountUnit 포함)")
	void listsAllThreeLevelsInDepthSortOrderIdOrder() throws Exception {
		// 넣는 순서(id 순서)와 기대 순서가 다르도록 sortOrder를 거꾸로 준다.
		int topB = insert(null, 1, "대분류B", 2, true, "50000001");
		int topA = insert(null, 1, "대분류A", 1, true, "50000000");
		int middleA2 = insert(topA, 2, "중분류A2", 2, true, "50000101");
		int middleA1 = insert(topA, 2, "중분류A1", 1, true, "50000100");
		int middleB1 = insert(topB, 2, "중분류B1", 1, true, "50000200");
		int leafA1b = insert(middleA1, 3, "소분류A1b", 5, true, "50001001");
		// sortOrder가 같으면 id 오름차순이다(leafA1a는 leafA1c보다 먼저 넣었다).
		int leafA1a = insert(middleA1, 3, "소분류A1a", 0, true, "50001000");
		int leafA1c = insert(middleA1, 3, "소분류A1c", 0, true, "50001002");
		int leafA2a = insert(middleA2, 3, "소분류A2a", 1, true, "50001100");

		List<Map<String, Object>> items = items(this.mvc.perform(as(get(CATEGORIES), AccountRole.CONSUMER)).andReturn());

		assertThat(items).extracting((item) -> item.get("id"))
			.containsExactly(topA, topB, middleA1, middleB1, middleA2, leafA1a, leafA1c, leafA2a, leafA1b);
		assertThat(items).allSatisfy((item) -> assertThat(item.keySet()).containsExactlyElementsOf(ITEM_FIELDS));
		assertThat(items.get(0)).containsExactlyEntriesOf(item(topA, null, 1, "대분류A", true, 1, "50000000"));
		assertThat(items.get(2)).containsExactlyEntriesOf(item(middleA1, topA, 2, "중분류A1", true, 1, "50000100"));
		assertThat(items.get(5)).containsExactlyEntriesOf(item(leafA1a, middleA1, 3, "소분류A1a", true, 0, "50001000"));
	}

	@Test
	@DisplayName("ROC-173: 부모가 자식보다 먼저 나와, depth 2 목록과 중분류별 depth 3 목록을 sortOrder 순서로 거를 수 있다")
	void parentsComeBeforeChildrenSoFrontCanFilterByDepth() throws Exception {
		int top = insert(null, 1, "식품", 0, true, "50000000");
		int middle2 = insert(top, 2, "과자", 2, true, "50000101");
		int middle1 = insert(top, 2, "라면", 1, true, "50000100");
		int leaf12 = insert(middle1, 3, "컵라면", 2, true, "50001001");
		int leaf21 = insert(middle2, 3, "스낵", 1, true, "50001100");
		int leaf11 = insert(middle1, 3, "봉지라면", 1, true, "50001000");

		List<Map<String, Object>> items = items(this.mvc.perform(as(get(CATEGORIES), AccountRole.COMPANY)).andReturn());

		List<Object> seen = new ArrayList<>();
		for (Map<String, Object> item : items) {
			Object parent = item.get("parentCategoryId");
			assertThat(parent == null || seen.contains(parent)).as("부모 %s가 자식 %s보다 먼저 나온다", parent, item.get("id"))
				.isTrue();
			seen.add(item.get("id"));
		}
		assertThat(items).filteredOn((item) -> Integer.valueOf(2).equals(item.get("depth")))
			.extracting((item) -> item.get("id"))
			.containsExactly(middle1, middle2);
		assertThat(items).filteredOn((item) -> Integer.valueOf(3).equals(item.get("depth")))
			.filteredOn((item) -> Integer.valueOf(middle1).equals(item.get("parentCategoryId")))
			.extracting((item) -> item.get("id"))
			.containsExactly(leaf11, leaf12);
		assertThat(items).filteredOn((item) -> Integer.valueOf(middle2).equals(item.get("parentCategoryId")))
			.extracting((item) -> item.get("id"))
			.containsExactly(leaf21);
	}

	@Test
	@DisplayName("ROC-173: isOpen이 false인 카테고리도 목록에 isOpen false로 나온다")
	void includesClosedCategories() throws Exception {
		int top = insert(null, 1, "식품", 0, true, "50000000");
		int closedMiddle = insert(top, 2, "준비중분류", 1, false, "50000100");
		int closedLeaf = insert(closedMiddle, 3, "준비중소분류", 1, false, "50001000");

		List<Map<String, Object>> items = items(this.mvc.perform(as(get(CATEGORIES), AccountRole.CONSUMER)).andReturn());

		assertThat(items).extracting((item) -> item.get("id")).containsExactly(top, closedMiddle, closedLeaf);
		assertThat(items).extracting((item) -> item.get("isOpen")).containsExactly(true, false, false);
	}

	@Test
	@DisplayName("ROC-173: naverCategoryCode가 NULL이면 키를 빼지 않고 null로 준다")
	void nullNaverCategoryCodeIsNull() throws Exception {
		int top = insert(null, 1, "식품", 0, true, null);

		List<Map<String, Object>> items = items(this.mvc.perform(as(get(CATEGORIES), AccountRole.OPERATOR)).andReturn());

		assertThat(items).hasSize(1);
		assertThat(items.get(0)).containsKey("naverCategoryCode")
			.containsEntry("naverCategoryCode", null)
			.containsEntry("id", top)
			.containsEntry("parentCategoryId", null);
	}

	@Test
	@DisplayName("ROC-180: 항목에 세부 카테고리 단위 amountUnit이 있고, 기본은 g이며 ml로 둔 카테고리는 ml이다")
	void itemsHaveAmountUnit() throws Exception {
		int top = insert(null, 1, "식품", 0, true, "50000000");
		int middle = insert(top, 2, "아이스크림/빙수", 1, true, "50000149");
		int iceCream = insert(middle, 3, "아이스크림", 1, true, "50023080");
		int cupNoodle = insert(middle, 3, "컵라면", 2, true, "50001001");
		this.jdbc.update("update category set \"amountUnit\" = 'ml' where id = ?", iceCream);

		List<Map<String, Object>> items = items(this.mvc.perform(as(get(CATEGORIES), AccountRole.COMPANY)).andReturn());

		assertThat(items).extracting((item) -> item.get("id")).containsExactly(top, middle, iceCream, cupNoodle);
		assertThat(items).extracting((item) -> item.get("amountUnit")).containsExactly("g", "g", "ml", "g");
	}

	@Test
	@DisplayName("ROC-173: 카테고리 표가 비어 있으면 200 items 빈 배열이다")
	void emptyTableReturnsEmptyItems() throws Exception {
		MvcResult result = this.mvc.perform(as(get(CATEGORIES), AccountRole.CONSUMER)).andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(200);
		Map<String, Object> body = JsonPath.read(body(result), "$");
		assertThat(body).containsOnlyKeys("items");
		assertThat(items(result)).isEmpty();
	}

	@ParameterizedTest(name = "{0}")
	@EnumSource(AccountRole.class)
	@DisplayName("ROC-173: 소비자·기업·운영자는 모두 200이다")
	void everyRoleCanList(AccountRole role) throws Exception {
		insert(null, 1, "식품", 0, true, "50000000");

		MvcResult result = this.mvc.perform(as(get(CATEGORIES), role)).andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(200);
		assertThat(items(result)).hasSize(1);
	}

	@Test
	@DisplayName("ROC-173: 비회원(토큰 없음)·잘못된 토큰·가입용 토큰은 401 UNAUTHORIZED이고 목록을 주지 않는다")
	void anonymousIsUnauthorized() throws Exception {
		insert(null, 1, "식품", 0, true, "50000000");
		String signupToken = "Bearer " + this.tokens.issueSignupToken("kakao", "uid-" + UUID.randomUUID());

		assertUnauthorized(this.mvc.perform(get(CATEGORIES)).andReturn());
		assertUnauthorized(
				this.mvc.perform(get(CATEGORIES).header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt")).andReturn());
		assertUnauthorized(
				this.mvc.perform(get(CATEGORIES).header(HttpHeaders.AUTHORIZATION, signupToken)).andReturn());
	}

	private int insert(Integer parentCategoryId, int depth, String name, int sortOrder, boolean isOpen,
			String naverCategoryCode) {
		return this.jdbc.queryForObject("""
				insert into category ("parentCategoryId", depth, name, "sortOrder", "isOpen", "naverCategoryCode")
				values (?, ?, ?, ?, ?, ?) returning id
				""", Integer.class, parentCategoryId, depth, name, sortOrder, isOpen, naverCategoryCode);
	}

	private static Map<String, Object> item(int id, Integer parentCategoryId, int depth, String name, boolean isOpen,
			int sortOrder, String naverCategoryCode) {
		Map<String, Object> item = new LinkedHashMap<>();
		item.put("id", id);
		item.put("parentCategoryId", parentCategoryId);
		item.put("depth", depth);
		item.put("name", name);
		item.put("isOpen", isOpen);
		item.put("sortOrder", sortOrder);
		item.put("naverCategoryCode", naverCategoryCode);
		item.put("amountUnit", "g");
		return item;
	}

	private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, AccountRole role) {
		return request.header(HttpHeaders.AUTHORIZATION,
				"Bearer " + this.tokens.issueAccessToken(UUID.randomUUID(), role));
	}

	private static List<Map<String, Object>> items(MvcResult result) throws Exception {
		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(200);
		return JsonPath.read(body(result), "$.items");
	}

	private static void assertUnauthorized(MvcResult result) throws Exception {
		assertThat(result.getResponse().getStatus()).isEqualTo(401);
		String body = body(result);
		assertThat((String) JsonPath.read(body, "$.error.code")).isEqualTo("UNAUTHORIZED");
		assertThat(body).doesNotContain("\"items\"");
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

}
