package com.naeilmarket.rocket.product.controller;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.common.web.RequestIdFilter;
import com.naeilmarket.rocket.shopping.persistence.ShoppingProductCursor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-194 자사 상품 목록 {@code GET /company/products}(API 명세서 §7, 공통 ADR-040 §1, FR-048, ADR
 * 2026-11-04-company-product-list)를 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다. 이 API를 다루는 QA TC·{@code .feature}는
 * 아직 없어 일반 통합 테스트로 쓴다(bdd-test "시나리오가 없을 때").
 *
 * <p>
 * 기업은 테스트마다 새로 만들어, 다른 테스트가 넣은 상품과 섞이지 않는다.
 */
@SpringBootTest(properties = "rocket.storage.public-base-url=" + CompanyProductListApiTests.IMAGE_BASE_URL + "/")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CompanyProductListApiTests {

	static final String IMAGE_BASE_URL = "https://cdn.test.example/images";

	private static final String COMPANY_PRODUCTS = "/api/v1/company/products";

	private static final Instant BASE_TIME = Instant.parse("2026-11-01T00:00:00Z");

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	// ===== 권한 =====

	@Test
	@DisplayName("ROC-194: 토큰이 없으면 401 UNAUTHORIZED")
	void withoutTokenIsUnauthorized() throws Exception {
		MvcResult result = this.mvc.perform(get(COMPANY_PRODUCTS)).andReturn();

		assertError(result, 401, "UNAUTHORIZED");
	}

	@ParameterizedTest(name = "{0} 토큰은 403 FORBIDDEN")
	@ValueSource(strings = { "CONSUMER", "OPERATOR" })
	@DisplayName("ROC-194: 기업이 아닌 계정은 403 FORBIDDEN이고 상품은 돌려주지 않는다")
	void nonCompanyIsForbidden(String role) throws Exception {
		Company company = company();
		UUID productId = listedProduct(company).insert();

		MvcResult result = this.mvc.perform(as(get(COMPANY_PRODUCTS), UUID.randomUUID(), AccountRole.valueOf(role)))
			.andReturn();

		assertError(result, 403, "FORBIDDEN");
		assertThat(body(result)).doesNotContain(company.productName()).doesNotContain(productId.toString());
	}

	@Test
	@DisplayName("ROC-194: 정지된 기업은 목록 대신 403 ACCOUNT_SUSPENDED이고, 잘못된 size보다 먼저 확인한다")
	void suspendedCompanyIsForbidden() throws Exception {
		Company company = company();
		listedProduct(company).insert();
		this.jdbc.update("update company set status = 'suspended' where id = ?", company.id());

		assertError(list(company.id(), "").andReturn(), 403, "ACCOUNT_SUSPENDED");
		assertError(list(company.id(), "size=0").andReturn(), 403, "ACCOUNT_SUSPENDED");
	}

	@Test
	@DisplayName("ROC-194: 토큰의 기업 계정이 없으면 401 UNAUTHORIZED(토큰 갱신과 같은 처리)")
	void unknownCompanyIsUnauthorized() throws Exception {
		assertError(list(UUID.randomUUID(), "").andReturn(), 401, "UNAUTHORIZED");
	}

	// ===== 범위 =====

	@Test
	@DisplayName("ROC-194: 자사 진열 중·내린 상품만 나오고 다른 기업·기존 상품·승인 전 등록 건은 나오지 않는다")
	void listsOnlyOwnListedAndHiddenProducts() throws Exception {
		Company mine = company();
		Company other = company();
		UUID listed = listedProduct(mine).at(0).insert();
		UUID hidden = listedProduct(mine).at(1).hidden().insert();
		UUID othersProduct = listedProduct(other).insert();
		UUID existing = existingProduct(mine.leafCategoryId());
		for (String draftStatus : List.of("draft", "pending", "rejected")) {
			this.jdbc.update("""
					insert into "productDraft" ("companyId", "entryPath", status) values (?, 'direct', ?)
					""", mine.id(), draftStatus);
		}

		List<String> myIds = ids(listBody(mine.id(), ""));
		List<String> otherIds = ids(listBody(other.id(), ""));

		assertThat(myIds).containsExactly(hidden.toString(), listed.toString());
		assertThat(myIds).doesNotContain(othersProduct.toString(), existing.toString());
		assertThat(otherIds).containsExactly(othersProduct.toString());
	}

	@Test
	@DisplayName("ROC-194: 상품이 없으면 200 { items: [], nextCursor: null }")
	void emptyList() throws Exception {
		Company company = company();

		String body = listBody(company.id(), "");

		assertThat((List<?>) JsonPath.read(body, "$.items")).isEmpty();
		assertThat(JsonPath.<Object>read(body, "$")).isInstanceOf(Map.class);
		assertThat((Map<String, Object>) JsonPath.read(body, "$")).containsOnlyKeys("items", "nextCursor")
			.containsEntry("nextCursor", null);
	}

	// ===== 응답 필드 =====

	@Test
	@DisplayName("ROC-194: 진열 중 상품 항목은 9개 필드를 모두 담고 hiddenAt은 null이다")
	void listedItemHasAllFields() throws Exception {
		Company company = company();
		Listed listed = listedProduct(company).at(5).insertListed();

		String body = listBody(company.id(), "");

		Map<String, Object> item = JsonPath.read(body, "$.items[0]");
		assertThat(item).containsOnlyKeys("id", "name", "price", "status", "listedAt", "productDraftId", "hiddenAt",
				"categoryPath", "mainImageUrl");
		assertThat(item.get("id")).isEqualTo(listed.productId().toString());
		assertThat(item.get("name")).isEqualTo(company.productName());
		assertThat(item.get("price")).isEqualTo(3000);
		assertThat(item.get("status")).isEqualTo("listed");
		assertThat(Instant.parse((String) item.get("listedAt"))).isEqualTo(BASE_TIME.plusSeconds(5));
		assertThat(item.get("productDraftId")).isEqualTo(listed.draftId().toString());
		assertThat(item).containsEntry("hiddenAt", null);
		assertThat(item.get("categoryPath")).isEqualTo(company.categoryPath());
		assertThat(item.get("mainImageUrl")).isEqualTo(IMAGE_BASE_URL + "/" + company.storageKey());
	}

	@Test
	@DisplayName("ROC-194: 내린 상품은 status hidden과 내린 시각 hiddenAt(ISO 8601 UTC)을 담고 listedAt은 그대로다")
	void hiddenItemHasHiddenAt() throws Exception {
		Company company = company();
		Instant hiddenAt = BASE_TIME.plusSeconds(3600);
		listedProduct(company).at(10).hiddenAt(hiddenAt).insert();

		String body = listBody(company.id(), "");

		assertThat((String) JsonPath.read(body, "$.items[0].status")).isEqualTo("hidden");
		assertThat(Instant.parse(JsonPath.read(body, "$.items[0].hiddenAt"))).isEqualTo(hiddenAt);
		assertThat(Instant.parse(JsonPath.read(body, "$.items[0].listedAt"))).isEqualTo(BASE_TIME.plusSeconds(10));
	}

	@Test
	@DisplayName("ROC-194: PATCH로 내린 상품은 목록에서 hidden과 hiddenAt으로 보인다")
	void productHiddenThroughApiShowsInList() throws Exception {
		Company company = company();
		Listed listed = listedProduct(company).insertListed();
		assertThat((String) JsonPath.read(listBody(company.id(), ""), "$.items[0].status")).isEqualTo("listed");

		this.mvc
			.perform(as(patch(COMPANY_PRODUCTS + "/" + listed.productId()), company.id(), AccountRole.COMPANY)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"status\":\"hidden\"}"))
			.andExpect(status().isOk());

		String body = listBody(company.id(), "");
		assertThat((String) JsonPath.read(body, "$.items[0].status")).isEqualTo("hidden");
		assertThat((String) JsonPath.read(body, "$.items[0].hiddenAt")).isNotNull();
	}

	@Test
	@DisplayName("ROC-194: categoryPath는 대분류 > 중분류 > 소분류 이름을 ' > '로 잇는다")
	void categoryPathJoinsThreeLevels() throws Exception {
		Company company = company();
		int top = category(1, null, "가공식품");
		int middle = category(2, top, "라면/면류");
		int leaf = category(3, middle, "비빔면");
		listedProduct(company).categoryId(leaf).insert();

		assertThat((String) JsonPath.read(listBody(company.id(), ""), "$.items[0].categoryPath"))
			.isEqualTo("가공식품 > 라면/면류 > 비빔면");
	}

	@Test
	@DisplayName("ROC-194: 상품이 대·중분류에 붙어 있으면(스키마가 막지 않음) 있는 단계까지만 잇는다")
	void categoryPathStopsAtAttachedLevel() throws Exception {
		Company company = company();
		int top = category(1, null, "음료");
		int middle = category(2, top, "탄산");
		listedProduct(company).at(0).categoryId(top).insert();
		listedProduct(company).at(1).categoryId(middle).insert();

		List<String> paths = JsonPath.read(listBody(company.id(), ""), "$.items[*].categoryPath");

		assertThat(paths).containsExactly("음료 > 탄산", "음료");
	}

	// ===== 정렬·페이지네이션 =====

	@Test
	@DisplayName("ROC-194: listedAt 내림차순, 같으면 id 내림차순으로 진열 중·내린 상품이 섞여 나온다")
	void ordersByListedAtThenIdDescending() throws Exception {
		Company company = company();
		UUID oldest = listedProduct(company).at(0).insert();
		UUID middleHidden = listedProduct(company).at(10).hidden().insert();
		UUID tieLow = listedProduct(company).at(20).id("00000000-0000-4000-8000-000000000001").insert();
		UUID tieHigh = listedProduct(company).at(20).hidden().id("ffffffff-0000-4000-8000-000000000001").insert();
		UUID newest = listedProduct(company).at(30).insert();

		assertThat(ids(listBody(company.id(), ""))).containsExactly(newest.toString(), tieHigh.toString(),
				tieLow.toString(), middleHidden.toString(), oldest.toString());
	}

	@Test
	@DisplayName("ROC-194: size만큼 끊어 nextCursor로 이어 읽으면 빠짐·중복 없이 마지막 페이지의 nextCursor는 null이다")
	void paginatesWithCursor() throws Exception {
		Company company = company();
		List<UUID> inserted = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			inserted.add(listedProduct(company).at(i).insert());
		}
		List<String> expected = new ArrayList<>(inserted.reversed().stream().map(UUID::toString).toList());

		String page1 = listBody(company.id(), "size=2");
		String cursor1 = JsonPath.read(page1, "$.nextCursor");
		String page2 = listBody(company.id(), "size=2&cursor=" + cursor1);
		String cursor2 = JsonPath.read(page2, "$.nextCursor");
		String page3 = listBody(company.id(), "size=2&cursor=" + cursor2);

		assertThat(ids(page1)).containsExactly(expected.get(0), expected.get(1));
		assertThat(ids(page2)).containsExactly(expected.get(2), expected.get(3));
		assertThat(ids(page3)).containsExactly(expected.get(4));
		assertThat(JsonPath.<Object>read(page3, "$.nextCursor")).isNull();
	}

	@Test
	@DisplayName("ROC-194: 상품 수가 size와 같으면 한 페이지에 다 담고 nextCursor는 null이다")
	void exactlyPageSizeHasNoNextCursor() throws Exception {
		Company company = company();
		listedProduct(company).at(0).insert();
		listedProduct(company).at(1).insert();

		String body = listBody(company.id(), "size=2");

		assertThat(ids(body)).hasSize(2);
		assertThat(JsonPath.<Object>read(body, "$.nextCursor")).isNull();
	}

	@Test
	@DisplayName("ROC-194: nextCursor는 마지막 항목의 {listedAt, id}를 base64url(패딩 없음)로 감싼 값이다")
	void nextCursorIsBase64UrlOfLastItem() throws Exception {
		Company company = company();
		listedProduct(company).at(0).insert();
		UUID second = listedProduct(company).at(1).insert();
		listedProduct(company).at(2).insert();

		String cursor = JsonPath.read(listBody(company.id(), "size=2"), "$.nextCursor");

		assertThat(cursor).matches("[A-Za-z0-9_-]+");
		String json = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
		assertThat((String) JsonPath.read(json, "$.id")).isEqualTo(second.toString());
		assertThat(Instant.parse(JsonPath.read(json, "$.listedAt"))).isEqualTo(BASE_TIME.plusSeconds(1));
	}

	@Test
	@DisplayName("ROC-194: size 기본값은 20이고 최대 100까지 받는다")
	void defaultAndMaxSize() throws Exception {
		Company company = company();
		for (int i = 0; i < 21; i++) {
			listedProduct(company).at(i).insert();
		}

		String defaultPage = listBody(company.id(), "");
		String maxPage = listBody(company.id(), "size=100");

		assertThat(ids(defaultPage)).hasSize(20);
		assertThat(JsonPath.<Object>read(defaultPage, "$.nextCursor")).isNotNull();
		assertThat(ids(maxPage)).hasSize(21);
		assertThat(JsonPath.<Object>read(maxPage, "$.nextCursor")).isNull();
	}

	@Test
	@DisplayName("ROC-194: 빈 cursor·size는 생략과 같다")
	void blankCursorAndSizeAreOmitted() throws Exception {
		Company company = company();
		listedProduct(company).insert();

		assertThat(ids(listBody(company.id(), "cursor=&size="))).hasSize(1);
	}

	@ParameterizedTest(name = "size={0}")
	@ValueSource(ints = { 1, 2 })
	@DisplayName("ROC-194: listedAt이 같은(마이크로초 포함) 상품도 id 내림차순으로 빠짐·중복 없이 끝까지 읽고, 커서·응답 listedAt이 마이크로초를 유지한다")
	void sameListedAtWithMicrosecondsPaginatesWithoutGapOrDuplicate(int size) throws Exception {
		Company company = company();
		Instant sameListedAt = Instant.parse("2026-11-01T00:00:00.123456Z");
		List<String> expected = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			expected.add(listedProduct(company).listedAt(sameListedAt).insert().toString());
		}
		// PostgreSQL uuid는 바이트 순서로 비교하고, 소문자 16진 문자열의 사전 순서와 같다.
		expected.sort(Comparator.reverseOrder());

		List<String> read = new ArrayList<>();
		String cursor = null;
		int pages = 0;
		do {
			String query = "size=" + size + ((cursor != null) ? "&cursor=" + cursor : "");
			String body = listBody(company.id(), query);
			read.addAll(ids(body));
			for (String listedAt : JsonPath.<List<String>>read(body, "$.items[*].listedAt")) {
				assertThat(listedAt).isEqualTo("2026-11-01T00:00:00.123456Z");
			}
			cursor = JsonPath.read(body, "$.nextCursor");
			if (cursor != null) {
				String json = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
				assertThat((String) JsonPath.read(json, "$.listedAt")).isEqualTo("2026-11-01T00:00:00.123456Z");
				assertThat((String) JsonPath.read(json, "$.id")).isEqualTo(ids(body).get(ids(body).size() - 1));
			}
			pages++;
		}
		while (cursor != null && pages < 10);

		assertThat(read).containsExactlyElementsOf(expected);
		assertThat(pages).isEqualTo((5 + size - 1) / size);
	}

	@Test
	@DisplayName("ROC-194: 한 기업 안에서 이미지·카테고리 깊이·내린 시각이 다른 상품은 각 항목에 자기 상품의 값이 실린다")
	void eachItemCarriesItsOwnImageCategoryAndHiddenAt() throws Exception {
		Company company = company();
		int top = category(1, null, "음료-" + UUID.randomUUID());
		String topName = this.jdbc.queryForObject("select name from category where id = ?", String.class, top);
		int middle = category(2, top, "탄산-" + UUID.randomUUID());
		String middleName = this.jdbc.queryForObject("select name from category where id = ?", String.class, middle);
		String otherKey = "product-images/" + UUID.randomUUID() + ".webp";
		UUID otherImageId = this.jdbc.queryForObject("""
				insert into "productImage" ("companyId", "imageType", "storageKey", "mimeType", "byteSize")
				values (?, 'upload', ?, 'image/webp', 2048) returning id
				""", UUID.class, company.id(), otherKey);
		Instant hiddenAt = BASE_TIME.plusSeconds(7200);
		UUID first = listedProduct(company).at(0).name("첫째 상품").insert();
		UUID second = listedProduct(company).at(10)
			.name("둘째 상품")
			.categoryId(middle)
			.imageId(otherImageId)
			.hiddenAt(hiddenAt)
			.insert();

		String body = listBody(company.id(), "");

		assertThat(ids(body)).containsExactly(second.toString(), first.toString());
		assertThat((String) JsonPath.read(body, "$.items[0].name")).isEqualTo("둘째 상품");
		assertThat((String) JsonPath.read(body, "$.items[0].status")).isEqualTo("hidden");
		assertThat(Instant.parse(JsonPath.read(body, "$.items[0].hiddenAt"))).isEqualTo(hiddenAt);
		assertThat((String) JsonPath.read(body, "$.items[0].categoryPath")).isEqualTo(topName + " > " + middleName);
		assertThat((String) JsonPath.read(body, "$.items[0].mainImageUrl")).isEqualTo(IMAGE_BASE_URL + "/" + otherKey);
		assertThat((String) JsonPath.read(body, "$.items[1].name")).isEqualTo("첫째 상품");
		assertThat((String) JsonPath.read(body, "$.items[1].status")).isEqualTo("listed");
		assertThat(JsonPath.<Object>read(body, "$.items[1].hiddenAt")).isNull();
		assertThat((String) JsonPath.read(body, "$.items[1].categoryPath")).isEqualTo(company.categoryPath());
		assertThat((String) JsonPath.read(body, "$.items[1].mainImageUrl"))
			.isEqualTo(IMAGE_BASE_URL + "/" + company.storageKey());
	}

	@Test
	@DisplayName("ROC-194: 다른 기업 상품의 (listedAt, id)로 만든 커서를 받아도 자기 상품만 돌려준다")
	void otherCompanysCursorStillReturnsOnlyOwnProducts() throws Exception {
		Company mine = company();
		Company other = company();
		listedProduct(mine).at(0).insert();
		UUID mineMiddle = listedProduct(mine).at(10).insert();
		listedProduct(mine).at(20).insert();
		UUID othersProduct = listedProduct(other).at(15).insert();
		String cursor = new ShoppingProductCursor(BASE_TIME.plusSeconds(15), othersProduct).encode();

		List<String> ids = ids(listBody(mine.id(), "cursor=" + cursor));

		assertThat(ids).hasSize(2).contains(mineMiddle.toString()).doesNotContain(othersProduct.toString());
		assertThat(Instant.parse(JsonPath.read(listBody(mine.id(), "cursor=" + cursor), "$.items[0].listedAt")))
			.isBefore(BASE_TIME.plusSeconds(15));
	}

	// ===== 입력 오류 =====

	@ParameterizedTest(name = "size={0}")
	@ValueSource(strings = { "0", "101", "-1", "abc", "1.5", "99999999999" })
	@DisplayName("ROC-194: 범위 밖이거나 정수가 아닌 size는 400 INVALID_INPUT, details.fields에 size")
	void invalidSize(String size) throws Exception {
		Company company = company();

		MvcResult result = list(company.id(), "size=" + size).andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactly("size");
	}

	@ParameterizedTest(name = "cursor={0}")
	@ValueSource(strings = { "not-base64!", "e30", "bm90LWpzb24" })
	@DisplayName("ROC-194: 해석할 수 없는 cursor는 400 INVALID_INPUT, details.fields에 cursor")
	void invalidCursor(String cursor) throws Exception {
		Company company = company();

		MvcResult result = list(company.id(), "cursor=" + cursor).andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactly("cursor");
	}

	@Test
	@DisplayName("ROC-194: 틀린 cursor와 size를 함께 보내면 틀린 항목을 모두 details.fields에 담는다")
	void invalidCursorAndSizeAreReportedTogether() throws Exception {
		Company company = company();

		MvcResult result = list(company.id(), "cursor=zzz&size=0").andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactlyInAnyOrder("cursor", "size");
	}

	// ===== 도우미 =====

	private ResultActions list(UUID companyId, String query) throws Exception {
		String uri = query.isEmpty() ? COMPANY_PRODUCTS : COMPANY_PRODUCTS + "?" + query;
		return this.mvc.perform(as(get(uri), companyId, AccountRole.COMPANY));
	}

	private String listBody(UUID companyId, String query) throws Exception {
		MvcResult result = list(companyId, query).andExpect(status().isOk()).andReturn();
		return body(result);
	}

	private static List<String> ids(String body) {
		return JsonPath.read(body, "$.items[*].id");
	}

	private static List<String> fieldNames(MvcResult result) throws Exception {
		return JsonPath.read(body(result), "$.error.details.fields[*].field");
	}

	private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, UUID accountId,
			AccountRole role) {
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.tokens.issueAccessToken(accountId, role));
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	private static void assertError(MvcResult result, int status, String code) throws Exception {
		assertThat(result.getResponse().getStatus()).isEqualTo(status);
		String requestId = result.getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(requestId).startsWith("req_");
		String body = body(result);
		assertThat((String) JsonPath.read(body, "$.error.code")).isEqualTo(code);
		assertThat((String) JsonPath.read(body, "$.error.message")).isEqualTo(ErrorCode.valueOf(code).message());
		assertThat((String) JsonPath.read(body, "$.error.requestId")).isEqualTo(requestId);
	}

	/** 기업과 그 기업의 3단계 카테고리·대표 이미지. 상품은 {@link #listedProduct}로 더한다. */
	private Company company() {
		String loginId = "co_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		String bizRegNo = String.valueOf(ThreadLocalRandom.current().nextLong(1_000_000_000L, 10_000_000_000L));
		String name = "가온식품-" + UUID.randomUUID().toString().substring(0, 8);
		UUID companyId = this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash") values (?, ?, ?, 'unused')
				returning id
				""", UUID.class, name, bizRegNo, loginId);
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		String topName = "대분류-" + suffix;
		String middleName = "중분류-" + suffix;
		String leafName = "소분류-" + suffix;
		int top = category(1, null, topName);
		int middle = category(2, top, middleName);
		int leaf = category(3, middle, leafName);
		String storageKey = "product-images/" + UUID.randomUUID() + ".png";
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("companyId", "imageType", "storageKey", "mimeType", "byteSize")
				values (?, 'upload', ?, 'image/png', 1024) returning id
				""", UUID.class, companyId, storageKey);
		return new Company(companyId, name, leaf, topName + " > " + middleName + " > " + leafName, imageId,
				storageKey, "그래놀라바 " + suffix);
	}

	private int category(int depth, Integer parentId, String name) {
		return this.jdbc.queryForObject("""
				insert into category (depth, "parentCategoryId", name, "naverCategoryCode") values (?, ?, ?, 'T-' || gen_random_uuid()) returning id
				""", Integer.class, depth, parentId, name);
	}

	private ProductBuilder listedProduct(Company company) {
		return new ProductBuilder(company);
	}

	/** 기업과 연결되지 않은 기존 상품(existing, companyId NULL). */
	private UUID existingProduct(int categoryId) {
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1) returning id
				""", UUID.class, "product-images/" + UUID.randomUUID() + ".png");
		return this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", name, price, "unitLabel", description, "mainProductImageId")
				values ('existing', ?, '기존 상품', 4500, '1개', '설명', ?) returning id
				""", UUID.class, categoryId, imageId);
	}

	private record Company(UUID id, String name, int leafCategoryId, String categoryPath, UUID imageId,
			String storageKey, String productName) {
	}

	private record Listed(UUID draftId, UUID productId) {
	}

	/**
	 * 승인돼 진열된 테스트 상품: 등록 건(approved)·수정본·진열 상품을 서로 잇는다. {@code insert()}는 상품 ID를 돌려주고,
	 * {@code insertListed()}는 등록 건 ID도 돌려준다.
	 */
	private final class ProductBuilder {

		private final Company company;

		private int categoryId;

		private Instant listedAt = BASE_TIME;

		private Instant hiddenAt;

		private String id;

		private String name;

		private UUID imageId;

		private ProductBuilder(Company company) {
			this.company = company;
			this.categoryId = company.leafCategoryId();
			this.name = company.productName();
			this.imageId = company.imageId();
		}

		ProductBuilder listedAt(Instant listedAt) {
			this.listedAt = listedAt;
			return this;
		}

		ProductBuilder name(String name) {
			this.name = name;
			return this;
		}

		ProductBuilder imageId(UUID imageId) {
			this.imageId = imageId;
			return this;
		}

		ProductBuilder at(int secondsAfterBase) {
			this.listedAt = BASE_TIME.plusSeconds(secondsAfterBase);
			return this;
		}

		ProductBuilder hidden() {
			return hiddenAt(this.listedAt.plusSeconds(1));
		}

		ProductBuilder hiddenAt(Instant hiddenAt) {
			this.hiddenAt = hiddenAt;
			return this;
		}

		ProductBuilder categoryId(int categoryId) {
			this.categoryId = categoryId;
			return this;
		}

		ProductBuilder id(String id) {
			this.id = id;
			return this;
		}

		UUID insert() {
			return insertListed().productId();
		}

		Listed insertListed() {
			UUID draftId = jdbc.queryForObject("""
					insert into "productDraft" ("companyId", "entryPath") values (?, 'direct') returning id
					""", UUID.class, this.company.id());
			UUID revisionId = jdbc.queryForObject("""
					insert into "productRevision"
					  ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel", "keyFeatures",
					   keywords, description, "mainProductImageId")
					values (?, 1, ?, ?, 3000, '120g', '간편 조리', array['키워드'], '기업이 쓴 상품 설명', ?) returning id
					""", UUID.class, draftId, this.name, this.categoryId, this.imageId);
			UUID productId = (this.id != null) ? UUID.fromString(this.id) : UUID.randomUUID();
			jdbc.update("""
					insert into product (id, "productType", "categoryId", "companyId", name, price, "unitLabel",
					  description, keywords, "mainProductImageId", "publishedProductRevisionId", status, "listedAt",
					  "hiddenAt")
					values (?, 'upcoming', ?, ?, ?, 3000, '120g', '기업이 쓴 상품 설명', array['키워드'], ?, ?, ?, ?, ?)
					""", productId, this.categoryId, this.company.id(), this.name,
					this.imageId, revisionId, (this.hiddenAt != null) ? "hidden" : "listed",
					OffsetDateTime.ofInstant(this.listedAt, ZoneOffset.UTC),
					(this.hiddenAt != null) ? Timestamp.from(this.hiddenAt) : null);
			jdbc.update("""
					update "productDraft" set status = 'approved', "latestProductRevisionId" = ?, "productId" = ?
					where id = ?
					""", revisionId, productId, draftId);
			return new Listed(draftId, productId);
		}

	}

}
