package com.naeilmarket.rocket.shopping;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ShoppingProductApiTests {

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
	@DisplayName("categoryId를 주면 그 카테고리와 정확히 같은 상품만 나오고 하위·다른 카테고리 상품은 빠진다")
	void listFiltersByExactCategory() throws Exception {
		int parent = insertCategory();
		int child = insertCategory(parent, 2);
		int other = insertCategory();
		UUID inParent = product(parent).insert();
		product(child).insert();
		product(other).insert();
		product(parent).status("hidden").insert();

		MvcResult result = this.mvc.perform(asConsumer(get(PRODUCTS).param("categoryId", String.valueOf(parent))))
			.andExpect(status().isOk())
			.andReturn();

		assertThat(ids(result)).containsExactly(inParent.toString());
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
	@DisplayName("keyword는 keywords 원소 중 하나라도 검색어를 포함하면 나오고, 대소문자를 구분하지 않으며 앞뒤 공백을 지운다")
	void listFiltersByKeywordPartialCaseInsensitive() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		UUID matchesSecond = product(categoryId).keywords("사과", "Fresh-" + token + "-Apple").insert();
		UUID matchesFirst = product(categoryId).keywords(token.toUpperCase(), "배").insert();
		// 상품명은 검색 대상이 아니다.
		product(categoryId).name(token).keywords("배").insert();
		product(categoryId).status("hidden").keywords(token).insert();

		MvcResult result = this.mvc
			.perform(asConsumer(get(PRODUCTS).param("keyword", "  " + token.toLowerCase() + "\t")))
			.andExpect(status().isOk())
			.andReturn();

		assertThat(ids(result)).containsExactlyInAnyOrder(matchesSecond.toString(), matchesFirst.toString());
	}

	@Test
	@DisplayName("keyword의 %·_·\\는 LIKE 특수문자가 아니라 글자 그대로 찾는다")
	void listKeywordEscapesLikeWildcards() throws Exception {
		int categoryId = insertCategory();
		String token = uniqueToken();
		UUID percent = product(categoryId).keywords(token + "100%").insert();
		product(categoryId).keywords(token + "1000").insert();
		UUID underscore = product(categoryId).keywords(token + "a_b").insert();
		product(categoryId).keywords(token + "axb").insert();
		UUID backslash = product(categoryId).keywords(token + "c\\d").insert();
		product(categoryId).keywords(token + "cd").insert();

		assertThat(ids(listByKeyword(token + "100%"))).containsExactly(percent.toString());
		assertThat(ids(listByKeyword(token + "a_b"))).containsExactly(underscore.toString());
		assertThat(ids(listByKeyword(token + "c\\d"))).containsExactly(backslash.toString());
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

	// ===== 도우미 =====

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

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	/** 대분류(depth 1) 카테고리를 새로 넣는다. */
	private int insertCategory() {
		return insertCategory(null, 1);
	}

	private int insertCategory(Integer parentCategoryId, int depth) {
		Integer id = this.jdbc.queryForObject(
				"insert into category (\"parentCategoryId\", depth, name) values (?, ?, ?) returning id", Integer.class,
				parentCategoryId, depth, "카테고리-" + UUID.randomUUID());
		return id;
	}

	private UUID insertImage(UUID companyId) {
		return this.jdbc.queryForObject("""
				insert into "productImage" ("companyId", "imageType", "storageKey", "mimeType", "byteSize")
				values (?, ?, ?, 'image/png', 1) returning id""", UUID.class, companyId,
				(companyId != null) ? "upload" : "internal", "test/" + UUID.randomUUID() + ".png");
	}

	private ProductFixture product(int categoryId) {
		return new ProductFixture(categoryId);
	}

	/**
	 * 진열 상품 한 행. 기본값은 기존 상품(existing, 기업 없음)·listed·지금 시각이다.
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

		private UUID id;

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

		ProductFixture id(UUID id) {
			this.id = id;
			return this;
		}

		UUID insert() {
			UUID imageId = insertImage(null);
			return ShoppingProductApiTests.this.jdbc.queryForObject("""
					insert into product (id, "productType", "categoryId", name, price, "unitLabel", description, keywords,
					  "mainProductImageId", status, "listedAt")
					values (coalesce(?, gen_random_uuid()), 'existing', ?, ?, ?, ?, ?, cast(? as text[]), ?, ?, ?)
					returning id""", UUID.class, this.id, this.categoryId, this.name, this.price, this.unitLabel,
					this.description, this.keywords, imageId, this.status, Timestamp.from(this.listedAt));
		}

	}

}
