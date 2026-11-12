package com.naeilmarket.rocket.worldcup.controller;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.dashboard.MetricsTestData;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;
import com.naeilmarket.rocket.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-290 월드컵 우승 랭킹 {@code GET /world-cups/{id}/ranking}(소비자)·{@code GET /company/world-cups/{id}/ranking}(기업)
 * (공통 ADR-070 결정 12·13, ADR 2026-11-12-world-cup-ranking-api)을 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 *
 * <p>
 * TC 시나리오 없음: ROC-290 — 월드컵 우승 랭킹.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class WorldCupRankingApiTests extends WorldCupApiTestBase {

	private static final String CONSUMER_PATH = "/api/v1/world-cups/";

	private static final String COMPANY_PATH = "/api/v1/company/world-cups/";

	private static final String RANKING = "/ranking";

	@Autowired
	private MutableClock clock;

	@AfterEach
	void resetClock() {
		this.clock.reset();
	}

	// ===== 소비자: 권한·오류 =====

	@Test
	@DisplayName("ROC-290: 소비자 랭킹은 토큰이 없으면 401 UNAUTHORIZED")
	void consumerWithoutTokenIsUnauthorized() throws Exception {
		assertError(this.mvc.perform(get(CONSUMER_PATH + UUID.randomUUID() + RANKING)).andReturn(), 401,
				"UNAUTHORIZED");
	}

	@ParameterizedTest(name = "{0} 토큰은 403 CONSUMER_ONLY")
	@ValueSource(strings = { "COMPANY", "OPERATOR" })
	@DisplayName("ROC-290: 소비자 랭킹은 기업·운영자 토큰이면 403 CONSUMER_ONLY이고 월드컵 내용을 돌려주지 않는다")
	void consumerRankingRejectsNonConsumer(String role) throws Exception {
		Company company = company();
		Cup cup = cup(company, "open");
		cup.win(0);

		MvcResult result = this.mvc
			.perform(as(get(CONSUMER_PATH + cup.id() + RANKING), UUID.randomUUID(), AccountRole.valueOf(role)))
			.andReturn();

		assertError(result, 403, "CONSUMER_ONLY");
		assertThat(body(result)).doesNotContain(cup.id().toString()).doesNotContain("후보");
	}

	@Test
	@DisplayName("ROC-290: 소비자 랭킹은 없는 월드컵이면 404 WORLD_CUP_NOT_FOUND")
	void consumerUnknownWorldCupIsNotFound() throws Exception {
		assertError(consumerRanking(UUID.randomUUID().toString()).andReturn(), 404, "WORLD_CUP_NOT_FOUND");
	}

	@ParameterizedTest(name = "[{index}] {0}")
	@ValueSource(strings = { "abc", "1-1-1-1-1", "123e4567-e89b-12d3-a456-42661417400", "123e4567e89b12d3a456426614174000" })
	@DisplayName("ROC-290: 소비자 랭킹은 형식이 틀린 월드컵 ID면 400 INVALID_INPUT(fields worldCupId)")
	void consumerMalformedIdIsBadRequest(String id) throws Exception {
		MvcResult result = consumerRanking(id).andReturn();

		assertError(result, 400, "INVALID_INPUT");
		assertThat(fieldNames(result)).containsExactly("worldCupId");
	}

	// ===== 응답 모양·정렬·계산 =====

	@Test
	@DisplayName("ROC-290: 후보 8개가 모두 나오고(우승 0회 포함) completedCount는 결과 수, 항목은 rank·product{id,name,imageUrl}·winCount·winRate다")
	void allEightCandidatesWithResponseShape() throws Exception {
		Company company = company();
		Cup cup = cup(company, "open");
		cup.win(0);
		cup.win(0);
		cup.win(3);

		String body = body(consumerRanking(cup.id().toString()).andExpect(status().isOk()).andReturn());

		assertThat((Map<String, Object>) JsonPath.read(body, "$")).containsOnlyKeys("completedCount", "items");
		assertThat((Integer) JsonPath.read(body, "$.completedCount")).isEqualTo(3);
		assertThat((List<?>) JsonPath.read(body, "$.items")).hasSize(8);
		Map<String, Object> first = JsonPath.read(body, "$.items[0]");
		assertThat(first).containsOnlyKeys("rank", "product", "winCount", "winRate");
		assertThat((Map<String, Object>) first.get("product")).containsOnlyKeys("id", "name", "imageUrl")
			.containsEntry("id", cup.products().get(0).toString())
			.containsEntry("name", cup.names().get(0))
			.satisfies((product) -> assertThat((String) product.get("imageUrl")).endsWith("/" + existingKey(cup.products().get(0))));
		assertThat((List<String>) JsonPath.read(body, "$.items[*].product.id")).containsExactlyInAnyOrderElementsOf(
				cup.products().stream().map(UUID::toString).toList());
		// 우승 0회 후보도 winCount 0으로 나온다
		assertThat((List<Integer>) JsonPath.read(body, "$.items[*].winCount")).containsExactly(2, 1, 0, 0, 0, 0, 0, 0);
	}

	@Test
	@DisplayName("ROC-290: winCount 내림차순, 우승 수가 같으면 상품 이름 오름차순이고 rank는 동점이어도 1~8 순번이다")
	void sortsByWinCountThenName() throws Exception {
		Company company = company();
		// 후보 이름의 가나다순: 가-사과 < 나-배 < 다-감 < 라-귤 < 마-딸기 < 바-포도 < 사-수박 < 아-참외
		Cup cup = cup(company, "open", "아-참외", "사-수박", "바-포도", "마-딸기", "라-귤", "다-감", "나-배", "가-사과");
		cup.win(0, 3); // 아-참외 3
		cup.win(2, 2); // 바-포도 2
		cup.win(4, 2); // 라-귤 2 (포도와 동점)
		cup.win(6, 2); // 나-배 2 (동점)
		cup.win(7, 1); // 가-사과 1
		cup.win(5, 1); // 다-감 1 (사과와 동점)

		String body = body(consumerRanking(cup.id().toString()).andExpect(status().isOk()).andReturn());

		assertThat((List<String>) JsonPath.read(body, "$.items[*].product.name")).containsExactly("아-참외", "나-배", "라-귤",
				"바-포도", "가-사과", "다-감", "마-딸기", "사-수박");
		assertThat((List<Integer>) JsonPath.read(body, "$.items[*].winCount")).containsExactly(3, 2, 2, 2, 1, 1, 0, 0);
		assertThat((List<Integer>) JsonPath.read(body, "$.items[*].rank")).containsExactly(1, 2, 3, 4, 5, 6, 7, 8);
	}

	@Test
	@DisplayName("ROC-290: 이름 순서는 DB 언어 설정과 무관한 문자 코드 순이고, 이름까지 같으면 상품 id 오름차순이다")
	void nameOrderIsCodeOrderAndIdBreaksFinalTie() throws Exception {
		Company company = company();
		// 이름이 같은 두 후보(5번·6번)의 id를 고정하고 큰 id를 먼저 insert한다. p.id 정렬이 없으면 insert 순서(큰 id 먼저)로
		// 나와 아래 단언이 실패한다. uuid는 부호 없는 바이트 순으로 비교한다(ffffffff… > 11111111…).
		UUID larger = UUID.fromString("ffffffff-ffff-4fff-8fff-ffffffffffff");
		UUID smaller = UUID.fromString("11111111-1111-4111-8111-111111111111");
		List<UUID> ids = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
				UUID.randomUUID(), larger, smaller, UUID.randomUUID());
		Cup cup = cup(company, "open", ids, "나상품", "가상품", "a상품", "A상품", "1상품", "같은이름", "같은이름", "다상품");

		String body = body(consumerRanking(cup.id().toString()).andExpect(status().isOk()).andReturn());

		assertThat((List<String>) JsonPath.read(body, "$.items[*].product.name")).containsExactly("1상품", "A상품", "a상품",
				"가상품", "같은이름", "같은이름", "나상품", "다상품");
		assertThat(JsonPath.<String>read(body, "$.items[4].product.id")).isEqualTo(smaller.toString());
		assertThat(JsonPath.<String>read(body, "$.items[5].product.id")).isEqualTo(larger.toString());
	}

	@Test
	@DisplayName("ROC-290: winRate는 winCount ÷ completedCount × 100을 소수 첫째 자리까지 HALF_UP으로 한 번 반올림한 JSON 숫자다(1/3 33.3, 2/3 66.7)")
	void winRateRoundsThirds() throws Exception {
		Company company = company();
		Cup cup = cup(company, "open");
		cup.win(0, 2);
		cup.win(1, 1);

		String body = body(consumerRanking(cup.id().toString()).andExpect(status().isOk()).andReturn());

		assertThat((List<Double>) JsonPath.read(body, "$.items[*].winRate")).containsExactly(66.7, 33.3, 0.0, 0.0, 0.0,
				0.0, 0.0, 0.0);
		assertThat(body).contains("\"winRate\":66.7").contains("\"winRate\":33.3").contains("\"winRate\":0.0");
	}

	@Test
	@DisplayName("ROC-290: 8번 중 1번이면 winRate 12.5, 전부 한 상품이면 100.0이다")
	void winRateEighthAndAll() throws Exception {
		Company company = company();
		Cup eighth = cup(company, "open");
		eighth.win(0, 1);
		eighth.win(1, 7);
		Cup all = cup(company, "open");
		all.win(2, 4);

		String eighthBody = body(consumerRanking(eighth.id().toString()).andExpect(status().isOk()).andReturn());
		String allBody = body(consumerRanking(all.id().toString()).andExpect(status().isOk()).andReturn());

		assertThat((List<Double>) JsonPath.read(eighthBody, "$.items[0:2].winRate")).containsExactly(87.5, 12.5);
		assertThat((List<Double>) JsonPath.read(allBody, "$.items[0:2].winRate")).containsExactly(100.0, 0.0);
		assertThat(allBody).contains("\"winRate\":100.0");
	}

	@Test
	@DisplayName("ROC-290: 결과가 없으면(completedCount 0) 후보 8개가 이름 순으로 나오고 winRate는 모두 0.0이다")
	void noResultsGivesZeroRates() throws Exception {
		Company company = company();
		Cup cup = cup(company, "open", "하", "파", "타", "카", "차", "자", "아", "사");

		String body = body(consumerRanking(cup.id().toString()).andExpect(status().isOk()).andReturn());

		assertThat((Integer) JsonPath.read(body, "$.completedCount")).isZero();
		assertThat((List<String>) JsonPath.read(body, "$.items[*].product.name")).containsExactly("사", "아", "자", "차", "카",
				"타", "파", "하");
		assertThat((List<Integer>) JsonPath.read(body, "$.items[*].winCount")).containsOnly(0);
		assertThat((List<Double>) JsonPath.read(body, "$.items[*].winRate")).containsOnly(0.0);
		assertThat(body).contains("\"winRate\":0.0").doesNotContain("\"winRate\":0,");
		assertThat((List<Integer>) JsonPath.read(body, "$.items[*].rank")).containsExactly(1, 2, 3, 4, 5, 6, 7, 8);
	}

	@Test
	@DisplayName("ROC-290: 같은 소비자가 같은 월드컵을 여러 번 마친 결과도 판마다 각각 센다")
	void sameConsumerRepeatsCountEach() throws Exception {
		Company company = company();
		Cup cup = cup(company, "open");
		UUID consumerId = consumer();
		addResultBy(cup.id(), consumerId, cup.products().get(2));
		addResultBy(cup.id(), consumerId, cup.products().get(2));
		addResultBy(cup.id(), consumerId, cup.products().get(5));

		String body = body(consumerRanking(cup.id().toString()).andExpect(status().isOk()).andReturn());

		assertThat((Integer) JsonPath.read(body, "$.completedCount")).isEqualTo(3);
		assertThat((List<Integer>) JsonPath.read(body, "$.items[0:2].winCount")).containsExactly(2, 1);
		assertThat((List<Double>) JsonPath.read(body, "$.items[0:2].winRate")).containsExactly(66.7, 33.3);
	}

	@Test
	@DisplayName("ROC-290: 다른 월드컵의 결과는 세지 않는다(같은 상품이 두 월드컵의 후보여도)")
	void countsOnlyThisWorldCup() throws Exception {
		Company company = company();
		Cup cup = cup(company, "open");
		UUID otherCup = worldCup(company, "다른 월드컵", 1);
		for (UUID product : cup.products()) {
			addCandidate(otherCup, product);
		}
		cup.win(0, 1);
		for (int i = 0; i < 5; i++) {
			addResult(otherCup, cup.products().get(0));
		}

		String body = body(consumerRanking(cup.id().toString()).andExpect(status().isOk()).andReturn());

		assertThat((Integer) JsonPath.read(body, "$.completedCount")).isEqualTo(1);
		assertThat((List<Integer>) JsonPath.read(body, "$.items[0:2].winCount")).containsExactly(1, 0);
		assertThat((List<Double>) JsonPath.read(body, "$.items[0:2].winRate")).containsExactly(100.0, 0.0);
	}

	@Test
	@DisplayName("ROC-290: 내려간(hidden) 상품도 후보면 이름·이미지 그대로 포함한다")
	void hiddenCandidateIsIncluded() throws Exception {
		Company company = company();
		Cup cup = cup(company, "open");
		this.jdbc.update("update product set status = 'hidden', \"hiddenAt\" = now() where id = ?",
				cup.products().get(4));
		cup.win(4, 2);

		String body = body(consumerRanking(cup.id().toString()).andExpect(status().isOk()).andReturn());

		assertThat((List<?>) JsonPath.read(body, "$.items")).hasSize(8);
		assertThat((Map<String, Object>) JsonPath.read(body, "$.items[0]")).containsEntry("winCount", 2);
		assertThat((Map<String, Object>) JsonPath.read(body, "$.items[0].product"))
			.containsEntry("id", cup.products().get(4).toString())
			.containsEntry("name", cup.names().get(4))
			.satisfies((product) -> assertThat((String) product.get("imageUrl")).endsWith("/" + existingKey(cup.products().get(4))));
	}

	@Test
	@DisplayName("ROC-290: 내린(closed) 월드컵도 소비자가 랭킹을 200으로 본다")
	void consumerCanSeeClosedWorldCup() throws Exception {
		Company company = company();
		Cup cup = cup(company, "closed");
		cup.win(1, 3);

		String body = body(consumerRanking(cup.id().toString()).andExpect(status().isOk()).andReturn());

		assertThat((Integer) JsonPath.read(body, "$.completedCount")).isEqualTo(3);
		assertThat((Map<String, Object>) JsonPath.read(body, "$.items[0]")).containsEntry("winCount", 3)
			.containsEntry("winRate", 100.0);
	}

	@Test
	@DisplayName("ROC-290: 운영자가 연 월드컵의 랭킹도 소비자가 볼 수 있다")
	void consumerCanSeeOperatorWorldCup() throws Exception {
		Company company = company();
		UUID cupId = operatorWorldCup("운영자 월드컵", 0);
		for (int i = 0; i < 8; i++) {
			addCandidate(cupId, upcoming(company, "운영자-후보-" + i + "-" + UUID.randomUUID(), i));
		}

		String body = body(consumerRanking(cupId.toString()).andExpect(status().isOk()).andReturn());

		assertThat((List<?>) JsonPath.read(body, "$.items")).hasSize(8);
	}

	@Test
	@DisplayName("ROC-290: 소비자 응답에 브랜드·회사명·상품 유형·기업 ID가 없다(BR-003)")
	void consumerResponseHasNoCompanyInfo() throws Exception {
		Company company = company();
		String companyName = this.jdbc.queryForObject("select name from company where id = ?", String.class,
				company.id());
		Cup cup = cup(company, "open");
		UUID existingProduct = existing("기존 " + UUID.randomUUID(), 0);
		this.jdbc.update("update \"worldCupCandidate\" set \"productId\" = ? where \"worldCupId\" = ? and \"productId\" = ?",
				existingProduct, cup.id(), cup.products().get(7));
		addResult(cup.id(), existingProduct);

		String body = body(consumerRanking(cup.id().toString()).andExpect(status().isOk()).andReturn());

		assertThat(body).doesNotContain(companyName)
			.doesNotContain("productType")
			.doesNotContain("upcoming")
			.doesNotContain("existing")
			.doesNotContain("companyId")
			.doesNotContain("brand")
			.doesNotContain("organizer")
			.doesNotContain(company.id().toString());
		assertThat((Map<String, Object>) JsonPath.read(body, "$.items[0].product")).containsOnlyKeys("id", "name",
				"imageUrl");
	}

	// ===== 기업 =====

	@Test
	@DisplayName("ROC-290: 기업 랭킹은 토큰이 없으면 401 UNAUTHORIZED")
	void companyWithoutTokenIsUnauthorized() throws Exception {
		assertError(this.mvc.perform(get(COMPANY_PATH + UUID.randomUUID() + RANKING)).andReturn(), 401,
				"UNAUTHORIZED");
	}

	@ParameterizedTest(name = "{0} 토큰은 403 FORBIDDEN")
	@ValueSource(strings = { "CONSUMER", "OPERATOR" })
	@DisplayName("ROC-290: 기업 랭킹은 기업이 아닌 계정이면 403 FORBIDDEN이고 월드컵 내용을 돌려주지 않는다")
	void companyRankingRejectsNonCompany(String role) throws Exception {
		Company company = company();
		Cup cup = cup(company, "open");
		cup.win(0);

		MvcResult result = this.mvc
			.perform(as(get(COMPANY_PATH + cup.id() + RANKING), UUID.randomUUID(), AccountRole.valueOf(role)))
			.andReturn();

		assertError(result, 403, "FORBIDDEN");
		assertThat(body(result)).doesNotContain(cup.id().toString()).doesNotContain("후보");
	}

	@Test
	@DisplayName("ROC-290: 기업은 자사 월드컵 랭킹을 200으로 보고 소비자 응답과 같은 모양·값이다")
	void companySeesOwnRankingSameAsConsumer() throws Exception {
		Company company = company();
		Cup cup = cup(company, "open");
		cup.win(0, 2);
		cup.win(1, 1);

		String companyBody = body(companyRanking(company.id(), cup.id().toString()).andExpect(status().isOk())
			.andReturn());
		String consumerBody = body(consumerRanking(cup.id().toString()).andExpect(status().isOk()).andReturn());

		assertThat(companyBody).isEqualTo(consumerBody);
		assertThat((Integer) JsonPath.read(companyBody, "$.completedCount")).isEqualTo(3);
		assertThat((List<Integer>) JsonPath.read(companyBody, "$.items[0:2].winCount")).containsExactly(2, 1);
	}

	@Test
	@DisplayName("ROC-290: 기업은 내린(closed) 자사 월드컵 랭킹도 200으로 본다")
	void companySeesClosedOwnWorldCup() throws Exception {
		Company company = company();
		Cup cup = cup(company, "closed");
		cup.win(3, 1);

		String body = body(companyRanking(company.id(), cup.id().toString()).andExpect(status().isOk()).andReturn());

		assertThat((Integer) JsonPath.read(body, "$.completedCount")).isEqualTo(1);
		assertThat((Map<String, Object>) JsonPath.read(body, "$.items[0]")).containsEntry("winCount", 1);
	}

	@Test
	@DisplayName("ROC-290: 다른 기업의 월드컵은 403 FORBIDDEN_COMPANY이고 그 월드컵의 내용을 돌려주지 않는다")
	void otherCompanyWorldCupIsForbidden() throws Exception {
		Company mine = company();
		Company other = company();
		Cup othersCup = cup(other, "open");
		othersCup.win(0, 2);

		MvcResult result = companyRanking(mine.id(), othersCup.id().toString()).andReturn();

		assertError(result, 403, "FORBIDDEN_COMPANY");
		assertThat(body(result)).doesNotContain("후보").doesNotContain(othersCup.products().get(0).toString());
	}

	@Test
	@DisplayName("ROC-290: 운영자가 연 월드컵은 어느 기업이든 403 FORBIDDEN_COMPANY")
	void operatorWorldCupIsForbiddenForCompany() throws Exception {
		Company company = company();
		UUID cupId = operatorWorldCup("운영자 월드컵", 0);

		assertError(companyRanking(company.id(), cupId.toString()).andReturn(), 403, "FORBIDDEN_COMPANY");
	}

	@Test
	@DisplayName("ROC-290: 기업 랭킹은 없는 월드컵 404 WORLD_CUP_NOT_FOUND, 형식이 틀린 ID 400 INVALID_INPUT(fields worldCupId)")
	void companyNotFoundAndMalformedId() throws Exception {
		Company company = company();

		assertError(companyRanking(company.id(), UUID.randomUUID().toString()).andReturn(), 404, "WORLD_CUP_NOT_FOUND");
		MvcResult malformed = companyRanking(company.id(), "not-a-uuid").andReturn();
		assertError(malformed, 400, "INVALID_INPUT");
		assertThat(fieldNames(malformed)).containsExactly("worldCupId");
	}

	@Test
	@DisplayName("ROC-290: 판정 순서는 형식 400 → 없음 404 → 소유 403이다(남의 월드컵인지는 있는 월드컵에서만 알린다)")
	void companyJudgementOrder() throws Exception {
		Company mine = company();
		Company other = company();
		Cup othersCup = cup(other, "open");

		assertError(companyRanking(mine.id(), "bad").andReturn(), 400, "INVALID_INPUT");
		assertError(companyRanking(mine.id(), UUID.randomUUID().toString()).andReturn(), 404, "WORLD_CUP_NOT_FOUND");
		assertError(companyRanking(mine.id(), othersCup.id().toString()).andReturn(), 403, "FORBIDDEN_COMPANY");
	}

	@Test
	@DisplayName("ROC-290: 정지된 기업은 403 ACCOUNT_SUSPENDED(월드컵 ID 형식보다 먼저)")
	void suspendedCompanyIsForbidden() throws Exception {
		Company company = company();
		Cup cup = cup(company, "open");
		this.jdbc.update("update company set status = 'suspended' where id = ?", company.id());

		assertError(companyRanking(company.id(), cup.id().toString()).andReturn(), 403, "ACCOUNT_SUSPENDED");
		assertError(companyRanking(company.id(), "bad").andReturn(), 403, "ACCOUNT_SUSPENDED");
	}

	@Test
	@DisplayName("ROC-290: 토큰의 기업 계정이 없으면 401 UNAUTHORIZED")
	void unknownCompanyIsUnauthorized() throws Exception {
		Company company = company();
		Cup cup = cup(company, "open");

		assertError(companyRanking(UUID.randomUUID(), cup.id().toString()).andReturn(), 401, "UNAUTHORIZED");
	}

	// ===== 읽기 전용·대시보드와 분리(BR-012) =====

	@Test
	@DisplayName("ROC-290: 랭킹 조회는 아무것도 바꾸지 않는다: 후보·결과·행동 이벤트 수가 그대로다")
	void rankingReadsOnly() throws Exception {
		Company company = company();
		Cup cup = cup(company, "open");
		cup.win(0, 2);
		int behaviorEvents = this.jdbc.queryForObject("select count(*) from \"behaviorEvent\"", Integer.class);

		consumerRanking(cup.id().toString()).andExpect(status().isOk());
		companyRanking(company.id(), cup.id().toString()).andExpect(status().isOk());

		assertThat(this.jdbc.queryForObject("select count(*) from \"worldCupCandidate\" where \"worldCupId\" = ?",
				Integer.class, cup.id()))
			.isEqualTo(8);
		assertThat(this.jdbc.queryForObject("select count(*) from \"worldCupResult\" where \"worldCupId\" = ?",
				Integer.class, cup.id()))
			.isEqualTo(2);
		assertThat(this.jdbc.queryForObject("select count(*) from \"behaviorEvent\"", Integer.class))
			.isEqualTo(behaviorEvents);
	}

	@Test
	@DisplayName("ROC-290: 월드컵 우승 결과와 랭킹 조회는 대시보드 지표(조회·구매·전환율)를 바꾸지 않는다(BR-012)")
	void dashboardMetricsAreUnchanged() throws Exception {
		Instant listedAt = Instant.parse("2026-10-26T01:00:00Z");
		Instant inPeriod = Instant.parse("2026-10-28T03:00:00Z");
		this.clock.fixAt(Instant.parse("2026-11-08T03:00:00Z"));
		MetricsTestData data = new MetricsTestData(this.jdbc);
		UUID companyId = data.insertCompany();
		TestProduct product = data.insertListedProduct(companyId, listedAt);
		UUID viewer = data.insertConsumer();
		UUID buyer = data.insertConsumer();
		data.view(product, viewer, inPeriod);
		data.view(product, buyer, inPeriod);
		data.purchase(product, buyer, inPeriod.plusSeconds(60));
		Company company = new Company(companyId, 0, null, null);
		UUID cupId = worldCup(company, "지표 월드컵", 0);
		addCandidate(cupId, product.id());
		for (int i = 0; i < 7; i++) {
			addCandidate(cupId, existing("기존-" + i + "-" + UUID.randomUUID(), i));
		}
		String before = metricsBody(companyId, product);

		for (int i = 0; i < 4; i++) {
			addResult(cupId, product.id());
		}
		consumerRanking(cupId.toString()).andExpect(status().isOk());
		companyRanking(companyId, cupId.toString()).andExpect(status().isOk());
		String after = metricsBody(companyId, product);

		assertThat(after).isEqualTo(before);
		assertThat((Map<String, Object>) JsonPath.read(after, "$.core")).containsEntry("views", 2)
			.containsEntry("purchases", 1)
			.containsEntry("uniqueViewers", 2)
			.containsEntry("uniqueBuyers", 1);
	}

	// ===== 도우미 =====

	private ResultActions consumerRanking(String worldCupId) throws Exception {
		return this.mvc.perform(as(get(CONSUMER_PATH + worldCupId + RANKING), consumer(), AccountRole.CONSUMER));
	}

	private ResultActions companyRanking(UUID companyId, String worldCupId) throws Exception {
		return this.mvc.perform(as(get(COMPANY_PATH + worldCupId + RANKING), companyId, AccountRole.COMPANY));
	}

	private String metricsBody(UUID companyId, TestProduct product) throws Exception {
		return body(this.mvc
			.perform(as(get("/api/v1/company/products/" + product.id() + "/metrics"), companyId, AccountRole.COMPANY))
			.andExpect(status().isOk())
			.andReturn());
	}

	private String existingKey(UUID productId) {
		return existingStorageKey(productId);
	}

	/**
	 * 후보 8개(자사 테스트 상품)를 가진 월드컵. 이름을 주지 않으면 {@code 후보-n-}으로 시작하는 서로 다른 이름이다. 이름은 후보
	 * 순서(0~7)대로 붙고 {@link Cup#win}의 인덱스도 같은 순서다.
	 */
	private Cup cup(Company company, String status, String... names) {
		return cup(company, status, null, names);
	}

	/**
	 * {@link #cup(Company, String, String...)}와 같고 상품 id를 후보 순서대로 지정한다(후보 순서가 곧 insert 순서다).
	 * @param ids 후보 8개의 상품 id. {@code null}이면 무작위
	 * @throws IllegalArgumentException 이름이 0개(기본 이름)도 8개도 아니거나 id가 8개가 아닐 때
	 */
	private Cup cup(Company company, String status, List<UUID> ids, String... names) {
		if (names.length != 0 && names.length != 8) {
			throw new IllegalArgumentException("후보 이름은 8개여야 합니다: " + names.length);
		}
		if (ids != null && ids.size() != 8) {
			throw new IllegalArgumentException("후보 id는 8개여야 합니다: " + ids.size());
		}
		List<String> candidateNames = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			candidateNames.add((names.length == 8) ? names[i] : "후보-" + i + "-" + UUID.randomUUID());
		}
		UUID cupId = "closed".equals(status) ? closedWorldCup(company, "닫힌 월드컵", 0, BASE_TIME.plusSeconds(100))
				: worldCup(company, "진행 중 월드컵", 0);
		List<UUID> products = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			UUID productId = upcomingWithId(company, (ids != null) ? ids.get(i) : UUID.randomUUID(),
					candidateNames.get(i), i);
			addCandidate(cupId, productId);
			products.add(productId);
		}
		return new Cup(cupId, products, candidateNames);
	}

	private final class Cup {

		private final UUID id;

		private final List<UUID> products;

		private final List<String> names;

		private Cup(UUID id, List<UUID> products, List<String> names) {
			this.id = id;
			this.products = products;
			this.names = names;
		}

		UUID id() {
			return this.id;
		}

		List<UUID> products() {
			return this.products;
		}

		List<String> names() {
			return this.names;
		}

		/** index번째 후보가 우승한 결과 한 건(소비자는 새로 만든다). */
		void win(int index) {
			addResult(this.id, this.products.get(index));
		}

		/** index번째 후보가 우승한 결과 times건. */
		void win(int index, int times) {
			for (int i = 0; i < times; i++) {
				win(index);
			}
		}

	}

}
