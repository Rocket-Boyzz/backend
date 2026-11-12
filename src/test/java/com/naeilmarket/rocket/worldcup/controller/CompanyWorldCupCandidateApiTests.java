package com.naeilmarket.rocket.worldcup.controller;

import java.util.ArrayList;
import java.util.Comparator;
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
 * TC 시나리오 없음: ROC-287 — 기업 월드컵 API. 기존 상품은 다른 테스트의 행과 섞이므로 이름 꼬리표(tag)를 검색어로 구분한다.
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
	@DisplayName("ROC-287: 항목은 id·name·price·unitLabel·imageUrl·productType 여섯 필드이고 회사 정보는 없다")
	void itemFields() throws Exception {
		Company company = company();
		UUID productId = upcoming(company, "그래놀라바", 0);

		String body = listBody(company.id(), "type=upcoming");

		Map<String, Object> item = JsonPath.read(body, "$.items[0]");
		assertThat(item).containsOnlyKeys("id", "name", "price", "unitLabel", "imageUrl", "productType");
		assertThat(item).containsEntry("id", productId.toString())
			.containsEntry("name", "그래놀라바")
			.containsEntry("price", 3000)
			.containsEntry("unitLabel", "120g")
			.containsEntry("productType", "upcoming");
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
