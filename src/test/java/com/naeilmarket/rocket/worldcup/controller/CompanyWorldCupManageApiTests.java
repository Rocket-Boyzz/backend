package com.naeilmarket.rocket.worldcup.controller;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-287 내 월드컵 목록 {@code GET /company/world-cups}와 내리기 {@code POST /company/world-cups/{id}/close}
 * (공통 ADR-070 제안, ADR 2026-11-12-company-world-cup-api)를 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 *
 * <p>
 * TC 시나리오 없음: ROC-287 — 기업 월드컵 API.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CompanyWorldCupManageApiTests extends WorldCupApiTestBase {

	private static final String WORLD_CUPS = "/api/v1/company/world-cups";

	// ===== 목록: 권한 =====

	@Test
	@DisplayName("ROC-287: 목록은 토큰이 없으면 401 UNAUTHORIZED")
	void listWithoutTokenIsUnauthorized() throws Exception {
		assertError(this.mvc.perform(get(WORLD_CUPS)).andReturn(), 401, "UNAUTHORIZED");
	}

	@ParameterizedTest(name = "{0} 토큰은 403 FORBIDDEN")
	@ValueSource(strings = { "CONSUMER", "OPERATOR" })
	@DisplayName("ROC-287: 목록은 기업이 아닌 계정이면 403 FORBIDDEN이고 월드컵을 돌려주지 않는다")
	void listNonCompanyIsForbidden(String role) throws Exception {
		Company company = company();
		UUID cupId = worldCup(company, "내 월드컵", 0);

		MvcResult result = this.mvc.perform(as(get(WORLD_CUPS), UUID.randomUUID(), AccountRole.valueOf(role)))
			.andReturn();

		assertError(result, 403, "FORBIDDEN");
		assertThat(body(result)).doesNotContain(cupId.toString());
	}

	@Test
	@DisplayName("ROC-287: 목록은 정지된 기업이면 403 ACCOUNT_SUSPENDED, 잘못된 size보다 먼저 확인한다")
	void listSuspendedCompanyIsForbidden() throws Exception {
		Company company = company();
		this.jdbc.update("update company set status = 'suspended' where id = ?", company.id());

		assertError(list(company.id(), "").andReturn(), 403, "ACCOUNT_SUSPENDED");
		assertError(list(company.id(), "size=0").andReturn(), 403, "ACCOUNT_SUSPENDED");
	}

	@Test
	@DisplayName("ROC-287: 목록은 토큰의 기업 계정이 없으면 401 UNAUTHORIZED")
	void listUnknownCompanyIsUnauthorized() throws Exception {
		assertError(list(UUID.randomUUID(), "").andReturn(), 401, "UNAUTHORIZED");
	}

	// ===== 목록: 내용 =====

	@Test
	@DisplayName("ROC-287: 목록은 자사 월드컵만 준다: 진행 중·닫힌 월드컵이 함께 나오고 다른 기업·운영자 월드컵은 나오지 않는다")
	void listsOnlyOwnWorldCups() throws Exception {
		Company mine = company();
		Company other = company();
		UUID open = worldCup(mine, "진행 중", 0);
		UUID closed = closedWorldCup(mine, "닫힘", 1, BASE_TIME.plusSeconds(100));
		UUID others = worldCup(other, "남의 월드컵", 2);
		UUID operators = operatorWorldCup("운영자 월드컵", 3);

		List<String> mineIds = ids(listBody(mine.id(), ""));

		assertThat(mineIds).containsExactly(closed.toString(), open.toString());
		assertThat(mineIds).doesNotContain(others.toString(), operators.toString());
		assertThat(ids(listBody(other.id(), ""))).containsExactly(others.toString());
	}

	@Test
	@DisplayName("ROC-287: 월드컵이 없으면 200 { items: [], nextCursor: null }")
	void emptyList() throws Exception {
		String body = listBody(company().id(), "");

		assertThat((List<?>) JsonPath.read(body, "$.items")).isEmpty();
		assertThat((Map<String, Object>) JsonPath.read(body, "$")).containsOnlyKeys("items", "nextCursor")
			.containsEntry("nextCursor", null);
	}

	@Test
	@DisplayName("ROC-287: 항목은 7개 필드이고 completedCount는 우승 결과 수(같은 소비자의 여러 번도 각각)다")
	void itemFields() throws Exception {
		Company company = company();
		UUID openCup = worldCup(company, "진행 중 월드컵", 0);
		Instant closedAt = BASE_TIME.plusSeconds(500);
		UUID closedCup = closedWorldCup(company, "닫힌 월드컵", 1, closedAt);
		this.jdbc.update("update \"worldCup\" set description = '소개' where id = ?", closedCup);
		UUID product = existing("기존 " + UUID.randomUUID(), 0);
		addCandidate(closedCup, product);
		addResult(closedCup, product);
		addResult(closedCup, product);
		addResult(closedCup, product);

		String body = listBody(company.id(), "");

		Map<String, Object> closedItem = JsonPath.read(body, "$.items[0]");
		assertThat(closedItem).containsOnlyKeys("id", "title", "description", "status", "createdAt", "closedAt",
				"completedCount");
		assertThat(closedItem).containsEntry("id", closedCup.toString())
			.containsEntry("title", "닫힌 월드컵")
			.containsEntry("description", "소개")
			.containsEntry("status", "closed")
			.containsEntry("completedCount", 3);
		assertThat(Instant.parse((String) closedItem.get("createdAt"))).isEqualTo(BASE_TIME.plusSeconds(1));
		assertThat(Instant.parse((String) closedItem.get("closedAt"))).isEqualTo(closedAt);
		Map<String, Object> openItem = JsonPath.read(body, "$.items[1]");
		assertThat(openItem).containsEntry("id", openCup.toString())
			.containsEntry("description", null)
			.containsEntry("status", "open")
			.containsEntry("closedAt", null)
			.containsEntry("completedCount", 0);
	}

	@Test
	@DisplayName("ROC-287: completedCount는 월드컵마다 그 월드컵의 결과만 센다")
	void completedCountIsPerWorldCup() throws Exception {
		Company company = company();
		UUID first = worldCup(company, "첫째", 0);
		UUID second = worldCup(company, "둘째", 1);
		UUID productA = existing("기존 " + UUID.randomUUID(), 0);
		UUID productB = existing("기존 " + UUID.randomUUID(), 1);
		addCandidate(first, productA);
		addCandidate(second, productA);
		addCandidate(second, productB);
		addResult(first, productA);
		addResult(second, productA);
		addResult(second, productB);
		addResult(second, productB);

		String body = listBody(company.id(), "");

		assertThat(ids(body)).containsExactly(second.toString(), first.toString());
		assertThat((List<Integer>) JsonPath.read(body, "$.items[*].completedCount")).containsExactly(3, 1);
	}

	// ===== 목록: 정렬·커서 =====

	@Test
	@DisplayName("ROC-287: createdAt·id 내림차순 keyset 커서로 이어 읽고 마지막 페이지의 nextCursor는 null이다")
	void paginatesWithCursor() throws Exception {
		Company company = company();
		List<UUID> created = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			created.add(worldCup(company, "월드컵 " + i, i));
		}
		List<String> expected = created.reversed().stream().map(UUID::toString).toList();

		List<String> collected = new ArrayList<>();
		String cursor = null;
		int pages = 0;
		do {
			String body = listBody(company.id(), "size=2" + ((cursor != null) ? "&cursor=" + cursor : ""));
			collected.addAll(ids(body));
			cursor = JsonPath.read(body, "$.nextCursor");
			pages++;
		}
		while (cursor != null);

		assertThat(collected).isEqualTo(expected);
		assertThat(pages).isEqualTo(3);
	}

	@Test
	@DisplayName("ROC-287: 같은 createdAt이면 id 내림차순이고, 페이지 경계에서 빠지거나 겹치지 않는다")
	void sameCreatedAtOrdersByIdDescending() throws Exception {
		Company company = company();
		List<String> expected = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			expected.add(worldCup(company, "같은 시각 " + i, 0).toString());
		}
		expected.sort(Comparator.reverseOrder());

		String first = listBody(company.id(), "size=3");
		String second = listBody(company.id(), "size=3&cursor=" + JsonPath.<String>read(first, "$.nextCursor"));

		List<String> all = new ArrayList<>(ids(first));
		all.addAll(ids(second));
		assertThat(all).isEqualTo(expected);
		assertThat(JsonPath.<Object>read(second, "$.nextCursor")).isNull();
	}

	@Test
	@DisplayName("ROC-287: size 기본값은 20이고 100까지 받는다")
	void defaultAndMaxSize() throws Exception {
		Company company = company();
		for (int i = 0; i < 21; i++) {
			worldCup(company, "월드컵 " + i, i);
		}

		assertThat(ids(listBody(company.id(), ""))).hasSize(20);
		assertThat(ids(listBody(company.id(), "size=100"))).hasSize(21);
		assertThat((String) JsonPath.read(listBody(company.id(), ""), "$.nextCursor")).isNotEmpty();
	}

	@Test
	@DisplayName("ROC-287: 틀린 cursor·size는 모두 모아 400 INVALID_INPUT(details.fields)")
	void invalidCursorAndSize() throws Exception {
		MvcResult both = list(company().id(), "cursor=!!&size=101").andReturn();

		assertError(both, 400, "INVALID_INPUT");
		assertThat(fieldNames(both)).containsExactlyInAnyOrder("cursor", "size");
		for (String size : List.of("0", "-1", "abc", "1.5")) {
			assertError(list(company().id(), "size=" + size).andReturn(), 400, "INVALID_INPUT");
		}
	}

	// ===== 내리기: 권한 =====

	@Test
	@DisplayName("ROC-287: 내리기는 토큰이 없으면 401 UNAUTHORIZED")
	void closeWithoutTokenIsUnauthorized() throws Exception {
		Company company = company();
		UUID cupId = worldCup(company, "월드컵", 0);

		assertError(this.mvc.perform(post(closePath(cupId))).andReturn(), 401, "UNAUTHORIZED");
		assertThat(statusOf(cupId)).isEqualTo("open");
	}

	@ParameterizedTest(name = "{0} 토큰은 403 FORBIDDEN")
	@ValueSource(strings = { "CONSUMER", "OPERATOR" })
	@DisplayName("ROC-287: 내리기는 기업이 아닌 계정이면 403 FORBIDDEN이고 월드컵은 그대로다")
	void closeNonCompanyIsForbidden(String role) throws Exception {
		Company company = company();
		UUID cupId = worldCup(company, "월드컵", 0);

		MvcResult result = this.mvc
			.perform(as(post(closePath(cupId)), UUID.randomUUID(), AccountRole.valueOf(role)))
			.andReturn();

		assertError(result, 403, "FORBIDDEN");
		assertThat(statusOf(cupId)).isEqualTo("open");
	}

	@Test
	@DisplayName("ROC-287: 정지된 기업도 자사 월드컵을 내릴 수 있다(상품 내리기와 같이 소유만 확인, 멱등)")
	void suspendedCompanyCanClose() throws Exception {
		Company company = company();
		UUID cupId = worldCup(company, "월드컵", 0);
		this.jdbc.update("update company set status = 'suspended' where id = ?", company.id());

		MvcResult first = close(company.id(), cupId.toString()).andReturn();
		MvcResult second = close(company.id(), cupId.toString()).andReturn();

		assertThat(first.getResponse().getStatus()).isEqualTo(200);
		assertThat((String) JsonPath.read(body(first), "$.status")).isEqualTo("closed");
		assertThat(body(second)).isEqualTo(body(first));
		assertThat(statusOf(cupId)).isEqualTo("closed");
		// 소유 확인은 그대로다: 남의 월드컵·없는 월드컵은 정지 기업에게도 403·404이고 ACCOUNT_SUSPENDED가 아니다.
		UUID othersCup = worldCup(company(), "남의 월드컵", 1);
		assertError(close(company.id(), othersCup.toString()).andReturn(), 403, "FORBIDDEN_COMPANY");
		assertError(close(company.id(), UUID.randomUUID().toString()).andReturn(), 404, "WORLD_CUP_NOT_FOUND");
		assertThat(statusOf(othersCup)).isEqualTo("open");
	}

	@Test
	@DisplayName("ROC-287: 토큰의 기업 계정이 없으면(기업 계정 확인을 하지 않으므로) 남의 월드컵과 같은 403 FORBIDDEN_COMPANY")
	void closeByUnknownCompanyIsForbidden() throws Exception {
		UUID cupId = worldCup(company(), "월드컵", 0);

		assertError(close(UUID.randomUUID(), cupId.toString()).andReturn(), 403, "FORBIDDEN_COMPANY");
		assertThat(statusOf(cupId)).isEqualTo("open");
	}

	// ===== 내리기: 동작 =====

	@Test
	@DisplayName("ROC-287: 진행 중 월드컵을 내리면 200과 status closed·closedAt이 함께 바뀌고 응답은 목록 항목과 같은 모양이다")
	void closesOpenWorldCup() throws Exception {
		Company company = company();
		UUID cupId = worldCup(company, "월드컵", 0);
		UUID product = existing("기존 " + UUID.randomUUID(), 0);
		addCandidate(cupId, product);
		addResult(cupId, product);
		addResult(cupId, product);

		MvcResult result = close(company.id(), cupId.toString()).andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(200);
		Map<String, Object> response = JsonPath.read(body(result), "$");
		assertThat(response).containsOnlyKeys("id", "title", "description", "status", "createdAt", "closedAt",
				"completedCount");
		assertThat(response).containsEntry("id", cupId.toString())
			.containsEntry("title", "월드컵")
			.containsEntry("description", null)
			.containsEntry("status", "closed")
			.containsEntry("completedCount", 2);
		Map<String, Object> row = this.jdbc.queryForMap("select status, \"closedAt\" from \"worldCup\" where id = ?",
				cupId);
		assertThat(row).containsEntry("status", "closed");
		Instant closedAt = ((java.sql.Timestamp) row.get("closedAt")).toInstant();
		assertThat(Instant.parse((String) response.get("closedAt"))).isEqualTo(closedAt);
		assertThat(closedAt).isAfter(Instant.parse((String) response.get("createdAt")));
		// 목록에도 닫힌 월드컵으로 보인다.
		assertThat((String) JsonPath.read(listBody(company.id(), ""), "$.items[0].status")).isEqualTo("closed");
	}

	@Test
	@DisplayName("ROC-287: 이미 닫힌 월드컵을 다시 내려도 200이고 closedAt은 처음 닫은 시각 그대로다")
	void closingAgainKeepsClosedAt() throws Exception {
		Company company = company();
		UUID cupId = worldCup(company, "월드컵", 0);

		String first = body(close(company.id(), cupId.toString()).andExpect(status().isOk()).andReturn());
		Thread.sleep(20);
		String second = body(close(company.id(), cupId.toString()).andExpect(status().isOk()).andReturn());

		assertThat(second).isEqualTo(first);
		assertThat((String) JsonPath.read(second, "$.closedAt")).isNotNull();
	}

	@Test
	@DisplayName("ROC-287: 이미 닫혀 있던 월드컵(시드)을 내려도 닫은 시각을 덮어쓰지 않는다")
	void closingSeededClosedWorldCupKeepsClosedAt() throws Exception {
		Company company = company();
		Instant closedAt = Instant.parse("2026-11-05T01:02:03.456789Z");
		UUID cupId = closedWorldCup(company, "닫힌 월드컵", 0, closedAt);

		MvcResult result = close(company.id(), cupId.toString()).andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(200);
		assertThat(Instant.parse(JsonPath.read(body(result), "$.closedAt"))).isEqualTo(closedAt);
		assertThat(this.jdbc.queryForObject("select \"closedAt\" from \"worldCup\" where id = ?", OffsetDateTime.class,
				cupId)
			.toInstant()).isEqualTo(closedAt);
	}

	@Test
	@DisplayName("ROC-287: 같은 월드컵을 동시에 내려도 모두 200이고 closedAt은 하나로 같다")
	void concurrentCloseKeepsOneClosedAt() throws Exception {
		Company company = company();
		UUID cupId = worldCup(company, "월드컵", 0);
		ExecutorService executor = Executors.newFixedThreadPool(4);
		try {
			List<Future<MvcResult>> futures = new ArrayList<>();
			for (int i = 0; i < 4; i++) {
				futures.add(executor.submit(() -> close(company.id(), cupId.toString()).andReturn()));
			}
			List<String> closedAts = new ArrayList<>();
			for (Future<MvcResult> future : futures) {
				MvcResult result = future.get();
				assertThat(result.getResponse().getStatus()).isEqualTo(200);
				closedAts.add(JsonPath.read(body(result), "$.closedAt"));
			}
			assertThat(closedAts).doesNotContainNull().containsOnly(closedAts.get(0));
			assertThat(Instant.parse(closedAts.get(0)))
				.isEqualTo(this.jdbc.queryForObject("select \"closedAt\" from \"worldCup\" where id = ?",
						OffsetDateTime.class, cupId)
					.toInstant());
		}
		finally {
			executor.shutdownNow();
		}
	}

	@Test
	@DisplayName("ROC-287: 후보와 우승 결과는 내려도 그대로 남는다")
	void closingKeepsCandidatesAndResults() throws Exception {
		Company company = company();
		UUID cupId = worldCup(company, "월드컵", 0);
		UUID product = existing("기존 " + UUID.randomUUID(), 0);
		addCandidate(cupId, product);
		addResult(cupId, product);

		close(company.id(), cupId.toString()).andExpect(status().isOk());

		assertThat(this.jdbc.queryForObject("select count(*) from \"worldCupCandidate\" where \"worldCupId\" = ?",
				Integer.class, cupId))
			.isEqualTo(1);
		assertThat(this.jdbc.queryForObject("select count(*) from \"worldCupResult\" where \"worldCupId\" = ?",
				Integer.class, cupId))
			.isEqualTo(1);
	}

	// ===== 내리기: 오류 =====

	@Test
	@DisplayName("ROC-287: 없는 월드컵은 404 WORLD_CUP_NOT_FOUND")
	void closeUnknownWorldCup() throws Exception {
		assertError(close(company().id(), UUID.randomUUID().toString()).andReturn(), 404, "WORLD_CUP_NOT_FOUND");
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "not-a-uuid", "1-1-1-1-1", "123" })
	@DisplayName("ROC-287: worldCupId가 uuid 형식이 아니면 400 INVALID_INPUT(fields worldCupId)")
	void closeInvalidId(String id) throws Exception {
		MvcResult result = close(company().id(), id).andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactly("worldCupId");
	}

	@Test
	@DisplayName("ROC-287: 다른 기업의 월드컵은 403 FORBIDDEN_COMPANY이고 월드컵은 바뀌지 않는다")
	void closeOtherCompanysWorldCup() throws Exception {
		Company mine = company();
		Company other = company();
		UUID othersCup = worldCup(other, "남의 비밀 월드컵 " + UUID.randomUUID().toString().substring(0, 8), 0);

		MvcResult result = close(mine.id(), othersCup.toString()).andReturn();

		assertError(result, 403, "FORBIDDEN_COMPANY");
		assertThat(body(result)).doesNotContain("남의 비밀 월드컵").doesNotContain(other.id().toString());
		assertThat(statusOf(othersCup)).isEqualTo("open");
	}

	@Test
	@DisplayName("ROC-287: 운영자 월드컵도 기업은 내릴 수 없다: 403 FORBIDDEN_COMPANY")
	void closeOperatorWorldCup() throws Exception {
		UUID operatorsCup = operatorWorldCup("운영자 월드컵", 0);

		assertError(close(company().id(), operatorsCup.toString()).andReturn(), 403, "FORBIDDEN_COMPANY");
		assertThat(statusOf(operatorsCup)).isEqualTo("open");
	}

	@Test
	@DisplayName("ROC-287: 내리기 경로에 GET을 보내면 405 METHOD_NOT_ALLOWED")
	void closeRejectsGet() throws Exception {
		Company company = company();

		MvcResult result = this.mvc
			.perform(as(get(closePath(worldCup(company, "월드컵", 0))), company.id(), AccountRole.COMPANY))
			.andReturn();

		assertError(result, 405, "METHOD_NOT_ALLOWED");
	}

	// ===== 도우미 =====

	private ResultActions list(UUID companyId, String query) throws Exception {
		MockHttpServletRequestBuilder request = get(WORLD_CUPS);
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

	private ResultActions close(UUID companyId, String worldCupId) throws Exception {
		return this.mvc.perform(as(post(WORLD_CUPS + "/" + worldCupId + "/close"), companyId, AccountRole.COMPANY));
	}

	private static String closePath(UUID worldCupId) {
		return WORLD_CUPS + "/" + worldCupId + "/close";
	}

	private String statusOf(UUID worldCupId) {
		return this.jdbc.queryForObject("select status from \"worldCup\" where id = ?", String.class, worldCupId);
	}

}
