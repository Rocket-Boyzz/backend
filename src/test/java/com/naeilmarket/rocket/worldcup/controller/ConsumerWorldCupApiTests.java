package com.naeilmarket.rocket.worldcup.controller;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.security.AccountRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-288 소비자 월드컵 조회 {@code GET /world-cups}(참여 가능 목록)와 {@code GET /world-cups/{id}}(대진, 후보 8개)
 * (공통 ADR-070 제안, ADR 2026-11-12-consumer-world-cup-api)를 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 *
 * <p>
 * TC 시나리오 없음: ROC-288 — 소비자 월드컵 조회.
 *
 * <p>
 * 목록은 DB의 진행 중 월드컵 전체이므로 다른 테스트가 남긴 월드컵과 섞이지 않게 테스트마다 먼저 진행 중인 월드컵을 모두 닫는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ConsumerWorldCupApiTests extends WorldCupApiTestBase {

	private static final String WORLD_CUPS = "/api/v1/world-cups";

	@BeforeEach
	void startFromNoOpenWorldCup() {
		closeAllOpenWorldCups();
	}

	// ===== 권한 =====

	@Test
	@DisplayName("ROC-288: 목록·상세는 토큰이 없으면 401 UNAUTHORIZED")
	void withoutTokenIsUnauthorized() throws Exception {
		assertError(this.mvc.perform(get(WORLD_CUPS)).andReturn(), 401, "UNAUTHORIZED");
		assertError(this.mvc.perform(get(WORLD_CUPS + "/" + UUID.randomUUID())).andReturn(), 401, "UNAUTHORIZED");
	}

	@ParameterizedTest(name = "{0} 토큰은 403 CONSUMER_ONLY")
	@ValueSource(strings = { "COMPANY", "OPERATOR" })
	@DisplayName("ROC-288: 소비자가 아닌 계정은 목록·상세 모두 403 CONSUMER_ONLY이고 월드컵을 돌려주지 않는다")
	void nonConsumerIsForbidden(String role) throws Exception {
		Company company = company();
		UUID cupId = worldCup(company, "참여 가능한 월드컵", 0);
		addEightCandidates(company, cupId);

		MvcResult list = this.mvc.perform(as(get(WORLD_CUPS), UUID.randomUUID(), AccountRole.valueOf(role)))
			.andReturn();
		MvcResult detail = this.mvc
			.perform(as(get(WORLD_CUPS + "/" + cupId), UUID.randomUUID(), AccountRole.valueOf(role)))
			.andReturn();

		assertError(list, 403, "CONSUMER_ONLY");
		assertError(detail, 403, "CONSUMER_ONLY");
		assertThat(body(list)).doesNotContain(cupId.toString());
		assertThat(body(detail)).doesNotContain(cupId.toString()).doesNotContain("후보-");
	}

	// ===== 목록: 내용 =====

	@Test
	@DisplayName("ROC-288: 진행 중 월드컵이 없으면 200 { items: [], nextCursor: null }")
	void emptyList() throws Exception {
		String body = listBody("");

		assertThat((List<?>) JsonPath.read(body, "$.items")).isEmpty();
		assertThat((Map<String, Object>) JsonPath.read(body, "$")).containsOnlyKeys("items", "nextCursor")
			.containsEntry("nextCursor", null);
	}

	@Test
	@DisplayName("ROC-288: 진행 중(open) 월드컵만 나오고 닫힌 월드컵은 나오지 않는다. 여러 기업의 월드컵이 함께 나온다")
	void listsOnlyOpenWorldCups() throws Exception {
		Company company = company();
		UUID open = worldCup(company, "진행 중", 0);
		UUID closed = closedWorldCup(company, "닫힘", 1, BASE_TIME.plusSeconds(100));
		UUID byOtherCompany = worldCup(company(), "다른 기업 월드컵", 2);

		List<String> ids = ids(listBody(""));

		assertThat(ids).containsExactly(byOtherCompany.toString(), open.toString());
		assertThat(ids).doesNotContain(closed.toString());
	}

	@Test
	@DisplayName("ROC-288·323: 항목은 id·title·description·roundSize·coverProducts 다섯 필드이고 roundSize는 8이다. description이 없으면 null이다")
	void itemFields() throws Exception {
		Company company = company();
		UUID withDescription = worldCup(company, "소개 있는 월드컵", 1);
		this.jdbc.update("update \"worldCup\" set description = '가장 맛있는 간식은?' where id = ?", withDescription);
		UUID withoutDescription = worldCup(company, "소개 없는 월드컵", 0);

		String body = listBody("");

		Map<String, Object> first = JsonPath.read(body, "$.items[0]");
		assertThat(first).containsOnlyKeys("id", "title", "description", "roundSize", "coverProducts")
			.containsEntry("id", withDescription.toString())
			.containsEntry("title", "소개 있는 월드컵")
			.containsEntry("description", "가장 맛있는 간식은?")
			.containsEntry("roundSize", 8);
		Map<String, Object> second = JsonPath.read(body, "$.items[1]");
		assertThat(second).containsEntry("id", withoutDescription.toString()).containsEntry("description", null);
	}

	@Test
	@DisplayName("ROC-288: 주최자(organizer)·기업·상품 유형·후보 정보는 목록에 싣지 않는다(BR-003)")
	void listHasNoOrganizerOrCompanyInfo() throws Exception {
		Company company = company();
		String companyName = this.jdbc.queryForObject("select name from company where id = ?", String.class,
				company.id());
		UUID cupId = worldCup(company, "기업 월드컵", 0);
		addEightCandidates(company, cupId);
		worldCup(company(), "다른 기업 월드컵", 1);

		String body = listBody("");

		assertThat(body).doesNotContain(companyName)
			.doesNotContain("organizer")
			.doesNotContain("companyId")
			.doesNotContain("productType")
			.doesNotContain("candidates")
			.doesNotContain("completedCount")
			.doesNotContain("status")
			.doesNotContain("createdAt");
	}

	@Test
	@DisplayName("ROC-288: 후보 상품이 내려가(hidden) 있어도 월드컵은 목록에 그대로 나온다(조회는 상품 상태를 보지 않는다. 내릴 때 닫는 것은 ROC-299)")
	void worldCupWithHiddenCandidateIsStillListed() throws Exception {
		Company company = company();
		UUID cupId = worldCup(company, "후보가 내려간 월드컵", 0);
		List<UUID> products = addEightCandidates(company, cupId);
		this.jdbc.update("update product set status = 'hidden', \"hiddenAt\" = now() where id = ?", products.get(0));

		assertThat(ids(listBody(""))).containsExactly(cupId.toString());
	}

	// ===== 목록: 정렬·커서·size =====

	@Test
	@DisplayName("ROC-288: createdAt·id 내림차순 keyset 커서로 이어 읽고 마지막 페이지의 nextCursor는 null이다")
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
			String body = listBody("size=2" + ((cursor != null) ? "&cursor=" + cursor : ""));
			collected.addAll(ids(body));
			cursor = JsonPath.read(body, "$.nextCursor");
			pages++;
		}
		while (cursor != null);

		assertThat(collected).isEqualTo(expected);
		assertThat(pages).isEqualTo(3);
	}

	@Test
	@DisplayName("ROC-288: 같은 createdAt이면 id 내림차순이고, 페이지 경계에서 빠지거나 겹치지 않는다")
	void sameCreatedAtOrdersByIdDescending() throws Exception {
		Company company = company();
		Instant sameTime = BASE_TIME.plusSeconds(10);
		List<String> created = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			created.add(worldCupCreatedAt(company, "같은 시각 " + i, sameTime).toString());
		}
		List<String> expected = created.stream().sorted(java.util.Comparator.reverseOrder()).toList();

		List<String> collected = new ArrayList<>();
		String cursor = null;
		do {
			String body = listBody("size=2" + ((cursor != null) ? "&cursor=" + cursor : ""));
			collected.addAll(ids(body));
			cursor = JsonPath.read(body, "$.nextCursor");
		}
		while (cursor != null);

		assertThat(collected).isEqualTo(expected);
	}

	@Test
	@DisplayName("ROC-288: size를 생략하면 20건씩 준다")
	void defaultSizeIsTwenty() throws Exception {
		Company company = company();
		for (int i = 0; i < 21; i++) {
			worldCup(company, "월드컵 " + i, i);
		}

		String body = listBody("");

		assertThat(ids(body)).hasSize(20);
		assertThat((String) JsonPath.read(body, "$.nextCursor")).isNotBlank();
	}

	@ParameterizedTest(name = "size={0}")
	@ValueSource(strings = { "0", "101", "-1", "abc", "1.5", "99999999999" })
	@DisplayName("ROC-288: 틀린 size는 400 INVALID_INPUT이고 details.fields에 size가 들어 있다")
	void invalidSize(String size) throws Exception {
		MvcResult result = list("size=" + size).andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactly("size");
	}

	@Test
	@DisplayName("ROC-288: size 1과 100은 받는다")
	void sizeBoundsAreAccepted() throws Exception {
		list("size=1").andExpect(status().isOk());
		list("size=100").andExpect(status().isOk());
	}

	@Test
	@DisplayName("ROC-288: 틀린 cursor와 size는 한 응답에 모두 알린다")
	void invalidCursorAndSizeAreReportedTogether() throws Exception {
		MvcResult result = list("cursor=not-a-cursor&size=0").andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactlyInAnyOrder("cursor", "size");
	}

	// ===== 상세: 오류 =====

	@Test
	@DisplayName("ROC-288: 없는 월드컵은 404 WORLD_CUP_NOT_FOUND")
	void unknownWorldCupIsNotFound() throws Exception {
		assertError(detail(UUID.randomUUID().toString()).andReturn(), 404, "WORLD_CUP_NOT_FOUND");
	}

	@Test
	@DisplayName("ROC-288: 닫힌 월드컵은 없는 월드컵과 같은 404 WORLD_CUP_NOT_FOUND이고 내용을 돌려주지 않는다")
	void closedWorldCupIsNotFound() throws Exception {
		Company company = company();
		UUID cupId = closedWorldCup(company, "닫힌 월드컵", 0, BASE_TIME.plusSeconds(10));
		addEightCandidates(company, cupId);

		MvcResult result = detail(cupId.toString()).andReturn();

		assertError(result, 404, "WORLD_CUP_NOT_FOUND");
		assertThat(body(result)).doesNotContain("닫힌 월드컵").doesNotContain("후보-");
	}

	@ParameterizedTest(name = "worldCupId={0}")
	@ValueSource(strings = { "not-a-uuid", "1-1-1-1-1", "12345678-1234-1234-1234-12345678901g", "123" })
	@DisplayName("ROC-288: 형식이 틀린 월드컵 ID는 400 INVALID_INPUT이고 details.fields에 worldCupId가 들어 있다")
	void malformedWorldCupId(String worldCupId) throws Exception {
		MvcResult result = detail(worldCupId).andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactly("worldCupId");
	}

	// ===== 상세: 내용 =====

	@Test
	@DisplayName("ROC-288: 상세는 월드컵 필드와 후보 8개를 주고, 후보는 id·name·price·unitLabel·imageUrl 다섯 필드다")
	void detailFields() throws Exception {
		Company company = company();
		UUID cupId = worldCup(company, "간식 월드컵", 0);
		this.jdbc.update("update \"worldCup\" set description = '최고의 간식을 골라 주세요' where id = ?", cupId);
		List<UUID> upcoming = new ArrayList<>(addEightCandidates(company, cupId).subList(0, 6));
		// 후보 8개 중 둘은 기존 상품으로 바꿔 두 종류가 한 대진에 섞이게 한다.
		this.jdbc.update("delete from \"worldCupCandidate\" where \"worldCupId\" = ? and \"productId\" in (?, ?)",
				cupId, upcomingId(cupId, 6), upcomingId(cupId, 7));
		UUID existingA = existing("기존-A-" + UUID.randomUUID(), 0);
		UUID existingB = existing("기존-B-" + UUID.randomUUID(), 1);
		addCandidate(cupId, existingA);
		addCandidate(cupId, existingB);

		MvcResult result = detail(cupId.toString()).andExpect(status().isOk()).andReturn();
		String body = body(result);

		Map<String, Object> cup = JsonPath.read(body, "$");
		assertThat(cup).containsOnlyKeys("id", "title", "description", "roundSize", "candidates")
			.containsEntry("id", cupId.toString())
			.containsEntry("title", "간식 월드컵")
			.containsEntry("description", "최고의 간식을 골라 주세요")
			.containsEntry("roundSize", 8);
		List<Map<String, Object>> candidates = JsonPath.read(body, "$.candidates");
		assertThat(candidates).hasSize(8);
		Set<String> expectedIds = new HashSet<>();
		upcoming.forEach((id) -> expectedIds.add(id.toString()));
		expectedIds.add(existingA.toString());
		expectedIds.add(existingB.toString());
		assertThat(candidates.stream().map((candidate) -> (String) candidate.get("id")).toList())
			.containsExactlyInAnyOrderElementsOf(expectedIds);
		for (Map<String, Object> candidate : candidates) {
			assertThat(candidate).containsOnlyKeys("id", "name", "price", "unitLabel", "imageUrl");
			assertThat((String) candidate.get("name")).isNotBlank();
			assertThat((String) candidate.get("imageUrl")).endsWith("/" + imageKeyOf(candidate));
		}
		Map<String, Object> existingItem = candidates.stream()
			.filter((candidate) -> existingA.toString().equals(candidate.get("id")))
			.findFirst()
			.orElseThrow();
		assertThat(existingItem).containsEntry("price", 4500).containsEntry("unitLabel", "1개");
		Map<String, Object> upcomingItem = candidates.stream()
			.filter((candidate) -> upcoming.get(0).toString().equals(candidate.get("id")))
			.findFirst()
			.orElseThrow();
		assertThat(upcomingItem).containsEntry("price", 3000).containsEntry("unitLabel", "120g");
	}

	@Test
	@DisplayName("ROC-288: description이 없으면 상세에서도 null이고 키를 뺀 것이 아니다")
	void detailWithoutDescription() throws Exception {
		Company company = company();
		UUID cupId = worldCup(company, "소개 없는 월드컵", 0);
		addEightCandidates(company, cupId);

		Map<String, Object> cup = JsonPath.read(body(detail(cupId.toString()).andReturn()), "$");

		assertThat(cup).containsEntry("description", null);
	}

	@Test
	@DisplayName("ROC-288: 상세에 회사명·브랜드·상품 유형(productType)·주최자·상품 설명은 없다(BR-003)")
	void detailHasNoCompanyBrandOrProductType() throws Exception {
		Company company = company();
		String companyName = this.jdbc.queryForObject("select name from company where id = ?", String.class,
				company.id());
		UUID cupId = worldCup(company, "블라인드 월드컵", 0);
		addEightCandidates(company, cupId);
		UUID existing = existing("기존 " + UUID.randomUUID(), 0);
		this.jdbc.update("delete from \"worldCupCandidate\" where \"worldCupId\" = ? and \"productId\" = ?", cupId,
				upcomingId(cupId, 0));
		addCandidate(cupId, existing);

		String body = body(detail(cupId.toString()).andReturn());

		assertThat(body).doesNotContain(companyName)
			.doesNotContain("productType")
			.doesNotContain("upcoming")
			.doesNotContain("existing")
			.doesNotContain("organizer")
			.doesNotContain("companyId")
			.doesNotContain("brand")
			.doesNotContain("기업이 쓴 상품 설명")
			.doesNotContain("keywords");
	}

	@Test
	@DisplayName("ROC-288: 후보 상품이 내려가(hidden) 있어도 8개를 그대로 준다(내릴 때 월드컵을 닫는 것은 ROC-299이고 조회는 상품 상태를 보지 않는다)")
	void hiddenCandidateIsStillShown() throws Exception {
		Company company = company();
		UUID cupId = worldCup(company, "후보가 내려간 월드컵", 0);
		List<UUID> products = addEightCandidates(company, cupId);
		this.jdbc.update("update product set status = 'hidden', \"hiddenAt\" = now() where id = ?", products.get(3));

		List<String> candidateIds = JsonPath.read(body(detail(cupId.toString()).andReturn()), "$.candidates[*].id");

		assertThat(candidateIds).hasSize(8).contains(products.get(3).toString());
	}

	@Test
	@DisplayName("ROC-288: 조회할 때마다 후보 순서를 섞는다: 후보 8개는 그대로이고 여러 번 부르면 순서가 바뀐다")
	void candidateOrderIsShuffledOnEveryRequest() throws Exception {
		Company company = company();
		UUID cupId = worldCup(company, "섞이는 월드컵", 0);
		Set<String> expected = new HashSet<>();
		addEightCandidates(company, cupId).forEach((id) -> expected.add(id.toString()));

		Set<List<String>> orders = new HashSet<>();
		for (int i = 0; i < 30; i++) {
			List<String> ids = JsonPath.read(body(detail(cupId.toString()).andReturn()), "$.candidates[*].id");
			assertThat(ids).containsExactlyInAnyOrderElementsOf(expected);
			orders.add(ids);
		}

		// 8개를 무작위로 섞은 순서가 30번 모두 같을 확률은 (1/40320)^29로 무시할 수 있다.
		assertThat(orders.size()).isGreaterThan(1);
	}

	@Test
	@DisplayName("ROC-288: 상세 조회는 아무것도 바꾸지 않는다: 후보·결과·행동 이벤트 수가 그대로다")
	void detailReadsOnly() throws Exception {
		Company company = company();
		UUID cupId = worldCup(company, "읽기 전용 월드컵", 0);
		List<UUID> products = addEightCandidates(company, cupId);
		addResult(cupId, products.get(0));
		int behaviorEvents = this.jdbc.queryForObject("select count(*) from \"behaviorEvent\"", Integer.class);

		detail(cupId.toString()).andExpect(status().isOk());
		listBody("");

		assertThat(this.jdbc.queryForObject("select count(*) from \"worldCupCandidate\" where \"worldCupId\" = ?",
				Integer.class, cupId))
			.isEqualTo(8);
		assertThat(this.jdbc.queryForObject("select count(*) from \"worldCupResult\" where \"worldCupId\" = ?",
				Integer.class, cupId))
			.isEqualTo(1);
		assertThat(this.jdbc.queryForObject("select count(*) from \"behaviorEvent\"", Integer.class))
			.isEqualTo(behaviorEvents);
	}

	// ===== 도우미 =====

	private ResultActions list(String query) throws Exception {
		return this.mvc.perform(as(get(WORLD_CUPS + (query.isEmpty() ? "" : "?" + query)), consumer(),
				AccountRole.CONSUMER));
	}

	private String listBody(String query) throws Exception {
		return body(list(query).andExpect(status().isOk()).andReturn());
	}

	private ResultActions detail(String worldCupId) throws Exception {
		return this.mvc.perform(as(get(WORLD_CUPS + "/" + worldCupId), consumer(), AccountRole.CONSUMER));
	}

	/** 월드컵의 {@code n}번째 후보(상품 id 순) 상품 id. 테스트가 후보를 지정해 바꿀 때 쓴다. */
	private UUID upcomingId(UUID worldCupId, int n) {
		return this.jdbc.queryForList("""
				select c."productId" from "worldCupCandidate" c join product p on p.id = c."productId"
				where c."worldCupId" = ? order by p.name
				""", UUID.class, worldCupId).get(n);
	}

	private String imageKeyOf(Map<String, Object> candidate) {
		return existingStorageKey(UUID.fromString((String) candidate.get("id")));
	}

}
