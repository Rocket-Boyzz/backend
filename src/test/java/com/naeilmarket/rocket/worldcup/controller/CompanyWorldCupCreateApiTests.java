package com.naeilmarket.rocket.worldcup.controller;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.security.AccountRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * ROC-287 월드컵 등록 {@code POST /company/world-cups}(공통 ADR-070 제안, ADR 2026-11-12-company-world-cup-api)를
 * PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 *
 * <p>
 * TC 시나리오 없음: ROC-287 — 기업 월드컵 API.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CompanyWorldCupCreateApiTests extends WorldCupApiTestBase {

	private static final String WORLD_CUPS = "/api/v1/company/world-cups";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	// ===== 권한 =====

	@Test
	@DisplayName("ROC-287: 토큰이 없으면 401 UNAUTHORIZED이고 아무것도 저장하지 않는다")
	void withoutTokenIsUnauthorized() throws Exception {
		MvcResult result = this.mvc
			.perform(post(WORLD_CUPS).contentType(MediaType.APPLICATION_JSON)
				.header("Idempotency-Key", key())
				.content(validBody(company())))
			.andReturn();

		assertError(result, 401, "UNAUTHORIZED");
	}

	@ParameterizedTest(name = "{0} 토큰은 403 FORBIDDEN")
	@ValueSource(strings = { "CONSUMER", "OPERATOR" })
	@DisplayName("ROC-287: 기업이 아닌 계정은 403 FORBIDDEN이고 월드컵을 만들지 않는다")
	void nonCompanyIsForbidden(String role) throws Exception {
		Company company = company();
		UUID accountId = UUID.randomUUID();
		String key = key();

		MockHttpServletRequestBuilder request = as(post(WORLD_CUPS), accountId, AccountRole.valueOf(role))
			.contentType(MediaType.APPLICATION_JSON)
			.header("Idempotency-Key", key)
			.content(validBody(company));
		assertError(this.mvc.perform(request).andReturn(), 403, "FORBIDDEN");

		assertThat(idempotencyRecords(accountId)).isZero();
		assertThat(worldCups(company.id())).isZero();
	}

	@Test
	@DisplayName("ROC-287: 정지된 기업은 403 ACCOUNT_SUSPENDED이고, 헤더·본문 검사보다 먼저 확인한다")
	void suspendedCompanyIsForbidden() throws Exception {
		Company company = company();
		String body = validBody(company);
		this.jdbc.update("update company set status = 'suspended' where id = ?", company.id());

		assertError(send(company.id(), key(), body).andReturn(), 403, "ACCOUNT_SUSPENDED");
		assertError(send(company.id(), null, "{}").andReturn(), 403, "ACCOUNT_SUSPENDED");
		assertThat(worldCups(company.id())).isZero();
	}

	@Test
	@DisplayName("ROC-287: 토큰의 기업 계정이 없으면 401 UNAUTHORIZED")
	void unknownCompanyIsUnauthorized() throws Exception {
		assertError(send(UUID.randomUUID(), key(), validBody(company())).andReturn(), 401, "UNAUTHORIZED");
	}

	// ===== 성공 =====

	@Test
	@DisplayName("ROC-287: 등록하면 201과 { id, title, description, status: open, createdAt, closedAt: null, completedCount: 0 }을 주고 후보 8행·기업 월드컵으로 저장한다")
	void createsWorldCup() throws Exception {
		Company company = company();
		List<UUID> products = candidates(company);
		String key = key();

		MvcResult result = send(company.id(), key, json(map("title", "신상 간식 월드컵", "description", "이번 달 신상품 대결",
				"productIds", products)))
			.andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(201);
		String body = body(result);
		Map<String, Object> response = JsonPath.read(body, "$");
		assertThat(response).containsOnlyKeys("id", "title", "description", "status", "createdAt", "closedAt",
				"completedCount");
		assertThat(response).containsEntry("title", "신상 간식 월드컵")
			.containsEntry("description", "이번 달 신상품 대결")
			.containsEntry("status", "open")
			.containsEntry("closedAt", null)
			.containsEntry("completedCount", 0);
		UUID id = UUID.fromString((String) response.get("id"));
		assertThat(Instant.parse((String) response.get("createdAt"))).isCloseTo(Instant.now(),
				org.assertj.core.api.Assertions.within(1, java.time.temporal.ChronoUnit.MINUTES));

		Map<String, Object> row = this.jdbc.queryForMap("""
				select title, description, "organizerType", "companyId", status, "closedAt" from "worldCup" where id = ?
				""", id);
		assertThat(row).containsEntry("title", "신상 간식 월드컵")
			.containsEntry("description", "이번 달 신상품 대결")
			.containsEntry("organizerType", "company")
			.containsEntry("companyId", company.id())
			.containsEntry("status", "open")
			.containsEntry("closedAt", null);
		assertThat(candidateIds(id)).containsExactlyInAnyOrderElementsOf(products);
		Map<String, Object> record = this.jdbc.queryForMap("""
				select "requestType", "resourceId", "accountRole" from "idempotencyRecord"
				where "accountId" = ? and "idempotencyKey" = ?
				""", company.id(), key);
		assertThat(record).containsEntry("requestType", "world_cup_create")
			.containsEntry("resourceId", id)
			.containsEntry("accountRole", "company");
	}

	@Test
	@DisplayName("ROC-287: 자사 테스트 상품 1개와 기존 상품 7개, 자사 테스트 상품만 8개도 모두 등록할 수 있다")
	void acceptsAnyMixWithAtLeastOneOwnTestProduct() throws Exception {
		Company company = company();
		List<UUID> oneOwn = new ArrayList<>(List.of(upcoming(company, "자사 " + UUID.randomUUID(), 0)));
		for (int i = 0; i < 7; i++) {
			oneOwn.add(existing("기존 " + UUID.randomUUID(), i));
		}
		List<UUID> allOwn = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			allOwn.add(upcoming(company, "자사 " + UUID.randomUUID(), i));
		}

		assertThat(create(company.id(), key(), "월드컵 1", null, oneOwn).andReturn().getResponse().getStatus())
			.isEqualTo(201);
		assertThat(create(company.id(), key(), "월드컵 2", null, allOwn).andReturn().getResponse().getStatus())
			.isEqualTo(201);
	}

	@Test
	@DisplayName("ROC-287: 제목과 설명의 앞뒤 공백을 지워 저장하고 응답한다")
	void trimsTitleAndDescription() throws Exception {
		Company company = company();

		String body = body(create(company.id(), key(), "  간식 월드컵\t", "  설명  ", candidates(company)).andReturn());

		assertThat((String) JsonPath.read(body, "$.title")).isEqualTo("간식 월드컵");
		assertThat((String) JsonPath.read(body, "$.description")).isEqualTo("설명");
		UUID id = UUID.fromString(JsonPath.read(body, "$.id"));
		assertThat(this.jdbc.queryForObject("select title from \"worldCup\" where id = ?", String.class, id))
			.isEqualTo("간식 월드컵");
	}

	@ParameterizedTest(name = "description {0}")
	@MethodSource("absentDescriptions")
	@DisplayName("ROC-287: 설명이 없거나 null이거나 공백뿐이면 null로 저장하고 응답한다(키는 남김)")
	void absentDescriptionIsStoredAsNull(String label, Map<String, Object> extra) throws Exception {
		Company company = company();
		Map<String, Object> request = map("title", "월드컵", "productIds", candidates(company));
		request.putAll(extra);

		MvcResult result = send(company.id(), key(), json(request)).andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(201);
		Map<String, Object> response = JsonPath.read(body(result), "$");
		assertThat(response).containsEntry("description", null);
		assertThat(this.jdbc.queryForObject("select description from \"worldCup\" where id = ?::uuid", String.class,
				response.get("id")))
			.isNull();
	}

	static Stream<Arguments> absentDescriptions() {
		return Stream.of(Arguments.of("생략", Map.of()), Arguments.of("null", nullDescription()),
				Arguments.of("빈 문자열", Map.of("description", "")), Arguments.of("공백뿐", Map.of("description", " \t ")));
	}

	private static Map<String, Object> nullDescription() {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("description", null);
		return map;
	}

	@Test
	@DisplayName("ROC-287: 제목은 30자, 설명은 40자까지 받고 글자 수는 코드 포인트로 센다(이모지 하나가 한 글자)")
	void acceptsTitleAndDescriptionAtLimits() throws Exception {
		Company company = company();

		assertThat(create(company.id(), key(), "가".repeat(30), "나".repeat(40), candidates(company)).andReturn()
			.getResponse()
			.getStatus()).isEqualTo(201);
		assertThat(create(company.id(), key(), "😀".repeat(30), "😀".repeat(40), candidates(company)).andReturn()
			.getResponse()
			.getStatus()).isEqualTo(201);
		assertThat(create(company.id(), key(), "a", null, candidates(company)).andReturn().getResponse().getStatus())
			.isEqualTo(201);
	}

	// ===== 입력 형식 =====

	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidFormats")
	@DisplayName("ROC-287: 제목·설명·productIds 형식이 틀리면 400 INVALID_INPUT이고 틀린 항목을 details.fields에 모두 담는다")
	void invalidFormat(String label, Map<String, Object> request, List<String> expectedFields) throws Exception {
		Company company = company();

		MvcResult result = send(company.id(), key(), json(request)).andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactlyInAnyOrderElementsOf(expectedFields);
		assertThat(worldCups(company.id())).isZero();
	}

	static Stream<Arguments> invalidFormats() {
		List<String> eight = randomIds(8).stream().map(UUID::toString).toList();
		Map<String, Object> noTitle = map("description", "설명", "productIds", eight);
		Map<String, Object> numberTitle = map("title", 123, "productIds", eight);
		Map<String, Object> nullTitle = map("productIds", eight);
		nullTitle.put("title", null);
		List<Object> badElements = new ArrayList<>(eight);
		badElements.set(1, "not-a-uuid");
		badElements.set(3, null);
		badElements.set(5, 42);
		return Stream.of(Arguments.of("제목 없음", noTitle, List.of("title")),
				Arguments.of("제목 null", nullTitle, List.of("title")),
				Arguments.of("제목이 문자열이 아님", numberTitle, List.of("title")),
				Arguments.of("빈 제목", map("title", "", "productIds", eight), List.of("title")),
				Arguments.of("공백뿐인 제목", map("title", " \t\n ", "productIds", eight), List.of("title")),
				Arguments.of("제목 31자", map("title", "가".repeat(31), "productIds", eight), List.of("title")),
				Arguments.of("이모지 31자 제목", map("title", "😀".repeat(31), "productIds", eight), List.of("title")),
				Arguments.of("NUL 문자가 든 제목", map("title", "a\u0000b", "productIds", eight), List.of("title")),
				Arguments.of("설명 41자", map("title", "월드컵", "description", "가".repeat(41), "productIds", eight),
						List.of("description")),
				Arguments.of("설명이 문자열이 아님", map("title", "월드컵", "description", 5, "productIds", eight),
						List.of("description")),
				Arguments.of("NUL 문자가 든 설명", map("title", "월드컵", "description", "a\u0000", "productIds", eight),
						List.of("description")),
				Arguments.of("productIds 없음", map("title", "월드컵"), List.of("productIds")),
				Arguments.of("productIds가 배열이 아님", map("title", "월드컵", "productIds", "abc"), List.of("productIds")),
				Arguments.of("productIds 원소가 uuid가 아님·null·숫자", map("title", "월드컵", "productIds", badElements),
						List.of("productIds[1]", "productIds[3]", "productIds[5]")),
				Arguments.of("제목·설명·productIds가 모두 틀림",
						map("title", "", "description", "가".repeat(41), "productIds", "x"),
						List.of("title", "description", "productIds")));
	}

	@Test
	@DisplayName("ROC-287: 본문이 없거나 JSON 객체가 아니면 400 INVALID_INPUT이고 필수 항목(title·productIds)을 알려 준다")
	void missingOrNonObjectBody() throws Exception {
		Company company = company();

		MvcResult empty = this.mvc
			.perform(as(post(WORLD_CUPS), company.id(), AccountRole.COMPANY).header("Idempotency-Key", key()))
			.andReturn();
		assertError(empty, 400, "INVALID_INPUT");
		assertThat(fieldNames(empty)).containsExactlyInAnyOrder("title", "productIds");

		MvcResult array = send(company.id(), key(), "[]").andReturn();
		assertError(array, 400, "INVALID_INPUT");
		assertThat(fieldNames(array)).containsExactlyInAnyOrder("title", "productIds");

		assertError(send(company.id(), key(), "{not json").andReturn(), 400, "INVALID_INPUT");
	}

	// ===== 후보 개수 =====

	@ParameterizedTest(name = "후보 {0}개")
	@ValueSource(ints = { 0, 1, 7, 9, 20, 1000 })
	@DisplayName("ROC-287: productIds가 8개가 아니면 400 WORLD_CUP_CANDIDATE_COUNT이고 상품이 있는지는 보지 않는다")
	void wrongCount(int count) throws Exception {
		Company company = company();

		MvcResult result = create(company.id(), key(), "월드컵", null, randomIds(count)).andReturn();

		assertError(result, 400, "WORLD_CUP_CANDIDATE_COUNT");
		assertThat((Integer) JsonPath.read(body(result), "$.error.details.required")).isEqualTo(8);
		assertThat((Integer) JsonPath.read(body(result), "$.error.details.actual")).isEqualTo(count);
		assertThat(worldCups(company.id())).isZero();
	}

	@Test
	@DisplayName("ROC-287: 개수는 distinct가 아니라 원소 수로 센다: 같은 상품 7개 + 다른 상품 1개는 8개라 개수 오류가 아니다")
	void countIsNumberOfElements() throws Exception {
		Company company = company();
		UUID own = upcoming(company, "자사 " + UUID.randomUUID(), 0);
		List<UUID> products = new ArrayList<>();
		for (int i = 0; i < 7; i++) {
			products.add(own);
		}
		products.add(existing("기존 " + UUID.randomUUID(), 0));

		MvcResult result = create(company.id(), key(), "월드컵", null, products).andReturn();

		assertError(result, 400, "INVALID_WORLD_CUP_CANDIDATE");
		assertThat((String) JsonPath.read(body(result), "$.error.details.reason")).isEqualTo("DUPLICATE_PRODUCT");
	}

	// ===== 후보 규칙 =====

	@Test
	@DisplayName("ROC-287: 같은 상품이 두 번 들어 있으면(대소문자만 다른 uuid 포함) 400 INVALID_WORLD_CUP_CANDIDATE, 아무것도 저장하지 않는다")
	void duplicateCandidate() throws Exception {
		Company company = company();
		List<UUID> products = candidates(company);
		UUID duplicated = products.get(2);
		products.set(7, duplicated);
		List<String> ids = new ArrayList<>(products.stream().map(UUID::toString).toList());
		ids.set(7, duplicated.toString().toUpperCase(Locale.ROOT));

		MvcResult result = send(company.id(), key(), json(map("title", "월드컵", "productIds", ids))).andReturn();

		assertError(result, 400, "INVALID_WORLD_CUP_CANDIDATE");
		assertThat((String) JsonPath.read(body(result), "$.error.details.reason")).isEqualTo("DUPLICATE_PRODUCT");
		assertThat((List<String>) JsonPath.read(body(result), "$.error.details.productIds"))
			.containsExactly(duplicated.toString());
		assertThat(worldCups(company.id())).isZero();
		assertThat(idempotencyRecords(company.id())).isZero();
	}

	@Test
	@DisplayName("ROC-287: 다른 기업의 테스트 상품은 후보가 될 수 없고, 없는 상품·내린 상품과 구분되지 않는다")
	void unavailableCandidates() throws Exception {
		Company company = company();
		Company other = company();
		UUID othersProduct = upcoming(other, "남의 상품 " + UUID.randomUUID(), 0);
		UUID hiddenOwn = hiddenUpcoming(company, "내린 내 상품 " + UUID.randomUUID());
		UUID hiddenExisting = hiddenExisting("내린 기존 상품 " + UUID.randomUUID());
		UUID missing = UUID.randomUUID();

		for (UUID bad : List.of(othersProduct, hiddenOwn, hiddenExisting, missing)) {
			List<UUID> products = candidates(company);
			products.set(4, bad);

			MvcResult result = create(company.id(), key(), "월드컵", null, products).andReturn();

			assertError(result, 400, "INVALID_WORLD_CUP_CANDIDATE");
			assertThat((String) JsonPath.read(body(result), "$.error.details.reason"))
				.isEqualTo("PRODUCT_NOT_AVAILABLE");
			assertThat((List<String>) JsonPath.read(body(result), "$.error.details.productIds"))
				.containsExactly(bad.toString());
			assertThat(body(result)).doesNotContain(other.id().toString());
		}
		assertThat(worldCups(company.id())).isZero();
	}

	@Test
	@DisplayName("ROC-287: 쓸 수 없는 상품이 여럿이면 요청 순서대로 모두 알려 준다")
	void unavailableCandidatesListedInRequestOrder() throws Exception {
		Company company = company();
		UUID hidden = hiddenExisting("내린 기존 상품 " + UUID.randomUUID());
		UUID missing = UUID.randomUUID();
		List<UUID> products = candidates(company);
		products.set(6, hidden);
		products.set(1, missing);

		MvcResult result = create(company.id(), key(), "월드컵", null, products).andReturn();

		assertError(result, 400, "INVALID_WORLD_CUP_CANDIDATE");
		assertThat((List<String>) JsonPath.read(body(result), "$.error.details.productIds"))
			.containsExactly(missing.toString(), hidden.toString());
	}

	@Test
	@DisplayName("ROC-287: 자사 테스트 상품이 하나도 없으면 400 INVALID_WORLD_CUP_CANDIDATE(reason NO_OWN_TEST_PRODUCT)")
	void noOwnTestProduct() throws Exception {
		Company company = company();
		List<UUID> products = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			products.add(existing("기존 " + UUID.randomUUID(), i));
		}

		MvcResult result = create(company.id(), key(), "월드컵", null, products).andReturn();

		assertError(result, 400, "INVALID_WORLD_CUP_CANDIDATE");
		assertThat((String) JsonPath.read(body(result), "$.error.details.reason")).isEqualTo("NO_OWN_TEST_PRODUCT");
		assertThat(worldCups(company.id())).isZero();
	}

	@Test
	@DisplayName("ROC-287: 검사 순서: 형식 → 개수 → 후보 규칙(중복 → 쓸 수 없는 상품 → 자사 테스트 상품)")
	void checkOrder() throws Exception {
		Company company = company();
		UUID hidden = hiddenExisting("내린 기존 상품 " + UUID.randomUUID());

		// 형식 오류와 개수 오류가 함께 있으면 형식 오류
		assertError(send(company.id(), key(), json(map("title", "", "productIds", randomIds(3)))).andReturn(), 400,
				"INVALID_INPUT");
		// 개수 오류와 후보 규칙 위반이 함께 있으면 개수 오류
		List<UUID> seven = candidates(company).subList(0, 7);
		seven.set(0, hidden);
		assertError(create(company.id(), key(), "월드컵", null, seven).andReturn(), 400, "WORLD_CUP_CANDIDATE_COUNT");
		// 중복과 쓸 수 없는 상품이 함께 있으면 중복
		List<UUID> both = candidates(company);
		both.set(0, hidden);
		both.set(7, both.get(3));
		MvcResult result = create(company.id(), key(), "월드컵", null, both).andReturn();
		assertError(result, 400, "INVALID_WORLD_CUP_CANDIDATE");
		assertThat((String) JsonPath.read(body(result), "$.error.details.reason")).isEqualTo("DUPLICATE_PRODUCT");
		// 쓸 수 없는 상품과 자사 테스트 상품 0개가 함께 있으면 쓸 수 없는 상품
		List<UUID> noOwn = new ArrayList<>();
		for (int i = 0; i < 7; i++) {
			noOwn.add(existing("기존 " + UUID.randomUUID(), i));
		}
		noOwn.add(hidden);
		MvcResult unavailable = create(company.id(), key(), "월드컵", null, noOwn).andReturn();
		assertThat((String) JsonPath.read(body(unavailable), "$.error.details.reason"))
			.isEqualTo("PRODUCT_NOT_AVAILABLE");
	}

	// ===== Idempotency-Key =====

	@Test
	@DisplayName("ROC-287: Idempotency-Key 헤더가 없거나 비었거나 255자를 넘으면 400 INVALID_INPUT(fields Idempotency-Key)이고 본문 검사보다 먼저다")
	void headerIsRequired() throws Exception {
		Company company = company();
		String valid = validBody(company);

		for (String key : new String[] { null, "", "   ", "k".repeat(256) }) {
			MvcResult result = send(company.id(), key, valid).andReturn();
			assertError(result, 400, "INVALID_INPUT");
			assertThat(fieldNames(result)).containsExactly("Idempotency-Key");
		}
		// 본문도 틀렸으면 헤더 오류만 먼저 알린다.
		MvcResult bothWrong = send(company.id(), null, "{}").andReturn();
		assertThat(fieldNames(bothWrong)).containsExactly("Idempotency-Key");
		assertThat(worldCups(company.id())).isZero();
		assertThat(send(company.id(), "k".repeat(255), valid).andReturn().getResponse().getStatus()).isEqualTo(201);
	}

	@Test
	@DisplayName("ROC-287: 같은 키·같은 본문으로 다시 보내면 월드컵을 새로 만들지 않고 처음과 같은 201 본문을 준다")
	void sameKeySameBodyReplaysFirstResponse() throws Exception {
		Company company = company();
		String key = key();
		String request = validBody(company);

		MvcResult first = send(company.id(), key, request).andReturn();
		MvcResult second = send(company.id(), key, request).andReturn();

		assertThat(first.getResponse().getStatus()).isEqualTo(201);
		assertThat(second.getResponse().getStatus()).isEqualTo(201);
		assertThat(body(second)).isEqualTo(body(first));
		assertThat(worldCups(company.id())).isEqualTo(1);
		UUID id = UUID.fromString(JsonPath.read(body(first), "$.id"));
		assertThat(candidateIds(id)).hasSize(8);
		assertThat(idempotencyRecords(company.id())).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-287: 재생은 현재 상태가 아니라 처음 응답과 같다: 그 사이 월드컵이 닫히고 후보 상품이 내려가도 처음 본문이 나온다")
	void replayIgnoresLaterChanges() throws Exception {
		Company company = company();
		List<UUID> products = candidates(company);
		String key = key();
		String request = json(map("title", "월드컵", "description", "소개", "productIds", products));
		MvcResult first = send(company.id(), key, request).andReturn();
		UUID id = UUID.fromString(JsonPath.read(body(first), "$.id"));
		this.jdbc.update("update \"worldCup\" set status = 'closed', \"closedAt\" = now() where id = ?", id);
		this.jdbc.update("update product set status = 'hidden', \"hiddenAt\" = now() where id = ?", products.get(0));

		MvcResult replay = send(company.id(), key, request).andReturn();

		assertThat(replay.getResponse().getStatus()).isEqualTo(201);
		assertThat(body(replay)).isEqualTo(body(first));
		assertThat((String) JsonPath.read(body(replay), "$.status")).isEqualTo("open");
	}

	@Test
	@DisplayName("ROC-287: 같은 키로 다른 본문(제목·설명·후보)을 보내면 409 CONFLICT이고 아무것도 더 만들지 않는다")
	void sameKeyDifferentBodyConflicts() throws Exception {
		Company company = company();
		List<UUID> products = candidates(company);
		String key = key();
		send(company.id(), key, json(map("title", "월드컵", "description", "소개", "productIds", products)))
			.andReturn();
		List<UUID> otherProducts = new ArrayList<>(products);
		otherProducts.set(0, upcoming(company, "다른 상품 " + UUID.randomUUID(), 9));

		for (Map<String, Object> changed : List.of(map("title", "다른 제목", "description", "소개", "productIds", products),
				map("title", "월드컵", "description", "다른 소개", "productIds", products),
				map("title", "월드컵", "productIds", products),
				map("title", "월드컵", "description", "소개", "productIds", otherProducts))) {
			assertError(send(company.id(), key, json(changed)).andReturn(), 409, "CONFLICT");
		}
		assertThat(worldCups(company.id())).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-287: 서버가 같게 보는 요청은 같은 요청이다: 앞뒤 공백·후보 순서·uuid 대소문자가 달라도 재생한다")
	void equivalentBodiesReplay() throws Exception {
		Company company = company();
		List<UUID> products = candidates(company);
		String key = key();
		MvcResult first = send(company.id(), key,
				json(map("title", "월드컵", "description", "소개", "productIds", products)))
			.andReturn();
		List<String> reordered = new ArrayList<>(products.reversed().stream().map(UUID::toString).toList());
		reordered.set(0, reordered.get(0).toUpperCase(Locale.ROOT));

		MvcResult replay = send(company.id(), key,
				json(map("title", " 월드컵 ", "description", " 소개 ", "productIds", reordered)))
			.andReturn();

		assertThat(replay.getResponse().getStatus()).isEqualTo(201);
		assertThat(body(replay)).isEqualTo(body(first));
		assertThat(worldCups(company.id())).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-287: 다른 키로 같은 본문을 보내면 월드컵을 하나 더 만든다")
	void differentKeyCreatesAnother() throws Exception {
		Company company = company();
		String request = validBody(company);

		String first = body(send(company.id(), key(), request).andReturn());
		String second = body(send(company.id(), key(), request).andReturn());

		assertThat((String) JsonPath.read(second, "$.id")).isNotEqualTo((String) JsonPath.read(first, "$.id"));
		assertThat(worldCups(company.id())).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-287: 같은 키도 기업이 다르면 서로 다른 요청이다")
	void sameKeyOfDifferentCompaniesAreIndependent() throws Exception {
		Company a = company();
		Company b = company();
		String key = key();

		assertThat(send(a.id(), key, validBody(a)).andReturn().getResponse().getStatus()).isEqualTo(201);
		assertThat(send(b.id(), key, validBody(b)).andReturn().getResponse().getStatus()).isEqualTo(201);
		assertThat(worldCups(a.id())).isEqualTo(1);
		assertThat(worldCups(b.id())).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-287: 업무 오류로 실패하면 멱등 기록도 남지 않아 같은 키로 고친 본문을 다시 보낼 수 있다")
	void failedRequestLeavesNoRecord() throws Exception {
		Company company = company();
		List<UUID> products = candidates(company);
		String key = key();
		List<UUID> broken = new ArrayList<>(products);
		broken.set(0, UUID.randomUUID());

		assertError(create(company.id(), key, "월드컵", null, broken).andReturn(), 400, "INVALID_WORLD_CUP_CANDIDATE");
		assertThat(idempotencyRecords(company.id())).isZero();

		assertThat(create(company.id(), key, "월드컵", null, products).andReturn().getResponse().getStatus())
			.isEqualTo(201);
		assertThat(worldCups(company.id())).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-287: 같은 키로 동시에 두 번 보내도 월드컵은 하나만 만들고 두 응답이 같다")
	void concurrentSameKeyCreatesOnce() throws Exception {
		Company company = company();
		String key = key();
		String request = validBody(company);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			List<Future<MvcResult>> futures = new ArrayList<>();
			for (int i = 0; i < 2; i++) {
				futures.add(executor.submit(() -> send(company.id(), key, request).andReturn()));
			}
			MvcResult one = futures.get(0).get();
			MvcResult two = futures.get(1).get();

			assertThat(one.getResponse().getStatus()).isEqualTo(201);
			assertThat(two.getResponse().getStatus()).isEqualTo(201);
			assertThat(body(one)).isEqualTo(body(two));
		}
		finally {
			executor.shutdownNow();
		}
		assertThat(worldCups(company.id())).isEqualTo(1);
	}

	// ===== 도우미 =====

	private org.springframework.test.web.servlet.ResultActions create(UUID companyId, String key, String title,
			String description, List<UUID> productIds) throws Exception {
		Map<String, Object> request = map("title", title, "productIds", productIds);
		if (description != null) {
			request.put("description", description);
		}
		return send(companyId, key, json(request));
	}

	private org.springframework.test.web.servlet.ResultActions send(UUID companyId, String key, String content)
			throws Exception {
		MockHttpServletRequestBuilder request = as(post(WORLD_CUPS), companyId, AccountRole.COMPANY)
			.contentType(MediaType.APPLICATION_JSON)
			.content(content);
		if (key != null) {
			request.header("Idempotency-Key", key);
		}
		return this.mvc.perform(request);
	}

	/** 자사 테스트 상품 3개와 기존 상품 5개(서로 다른 상품 8개). */
	private List<UUID> candidates(Company company) {
		List<UUID> products = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			products.add(upcoming(company, "자사 후보 " + UUID.randomUUID(), i));
		}
		for (int i = 0; i < 5; i++) {
			products.add(existing("기존 후보 " + UUID.randomUUID(), i));
		}
		return products;
	}

	private String validBody(Company company) {
		return json(map("title", "월드컵", "description", "소개", "productIds", candidates(company)));
	}

	private List<UUID> candidateIds(UUID worldCupId) {
		return this.jdbc.queryForList("select \"productId\" from \"worldCupCandidate\" where \"worldCupId\" = ?",
				UUID.class, worldCupId);
	}

	private int worldCups(UUID companyId) {
		return this.jdbc.queryForObject("select count(*) from \"worldCup\" where \"companyId\" = ?", Integer.class,
				companyId);
	}

	private int idempotencyRecords(UUID accountId) {
		return this.jdbc.queryForObject("select count(*) from \"idempotencyRecord\" where \"accountId\" = ?",
				Integer.class, accountId);
	}

	private static String key() {
		return "wc-" + UUID.randomUUID();
	}

	private static List<UUID> randomIds(int count) {
		List<UUID> ids = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			ids.add(UUID.randomUUID());
		}
		return ids;
	}

	private static Map<String, Object> map(Object... keyValues) {
		Map<String, Object> map = new LinkedHashMap<>();
		for (int i = 0; i < keyValues.length; i += 2) {
			map.put((String) keyValues[i], keyValues[i + 1]);
		}
		return map;
	}

	private static String json(Object value) {
		return JSON.writeValueAsString(value);
	}

}
