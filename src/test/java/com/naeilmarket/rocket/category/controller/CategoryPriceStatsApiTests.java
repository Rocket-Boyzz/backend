package com.naeilmarket.rocket.category.controller;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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

/**
 * ROC-123 카테고리 가격 참고 통계 API({@code GET /api/v1/categories/{categoryId}/price-stats}, API 명세서 §5 #10,
 * ADR 2026-11-03-category-price-stats)를 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다. 산식은 ai
 * {@code docs/data/category-price-stat.md} 1~4절(100g(ml)당 가격의 중앙값·25%·75% 분위수, 표본 5개 미만이면 insufficient)이다.
 *
 * <p>
 * 테스트끼리 같은 DB를 쓰므로 카테고리를 매번 새로 만들고, 확인은 그 카테고리 ID로 좁힌다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CategoryPriceStatsApiTests {

	private static final String METHOD_VERSION = "v1-per100-median-iqr";

	private static final List<String> RESPONSE_FIELDS = List.of("categoryId", "status", "sampleCount", "medianPrice",
			"p25Price", "p75Price", "methodVersion", "computedAt", "amountUnit");

	/**
	 * ai 문서 4절 파이/케익 표본 13개의 판매 가격·전체 중량(g). 100g당 가격 순서와 다르게 섞어 넣어 정렬을 SQL이 하는지 함께 본다.
	 */
	private static final int[][] PIE_CAKE = { { 5590, 300 }, { 9720, 1053 }, { 4320, 171 }, { 5590, 408 },
			{ 3590, 192 }, { 4590, 468 }, { 5280, 240 }, { 3990, 324 }, { 5590, 408 }, { 4380, 232 }, { 5490, 336 },
			{ 3590, 192 }, { 5090, 215 } };

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Test
	@DisplayName("ROC-123: ai 문서 4절 파이/케익 표본 13개 → ok, 중앙값 1,863 · 25% 1,370 · 75% 1,888, 저장된 평균 1,700")
	void pieCakeExampleMatchesDocument() throws Exception {
		int categoryId = leafCategory("g");
		List<UUID> ids = new ArrayList<>();
		for (int[] row : PIE_CAKE) {
			ids.add(existing(categoryId, row[0], row[1], "g"));
		}

		Map<String, Object> body = priceStats(categoryId);

		assertThat(body.keySet()).containsExactlyElementsOf(RESPONSE_FIELDS);
		assertThat(body).containsEntry("categoryId", categoryId)
			.containsEntry("status", "ok")
			.containsEntry("sampleCount", 13)
			.containsEntry("medianPrice", 1863)
			.containsEntry("p25Price", 1370)
			.containsEntry("p75Price", 1888)
			.containsEntry("methodVersion", METHOD_VERSION)
			.containsEntry("amountUnit", "g");
		Map<String, Object> row = latestRow(categoryId);
		assertThat(row).containsEntry("status", "ok")
			.containsEntry("sampleCount", 13)
			.containsEntry("medianPrice", 1863)
			.containsEntry("refLowPrice", 1370)
			.containsEntry("refHighPrice", 1888)
			.containsEntry("avgPrice", 1700)
			.containsEntry("methodVersion", METHOD_VERSION);
		assertThat(Instant.parse((String) body.get("computedAt")))
			.isEqualTo(((Timestamp) row.get("computedAt")).toInstant());
		// PostgreSQL uuid 순서는 바이트 순서라 소문자 16진 문자열 순서와 같다(Java UUID.compareTo는 부호 있는 비교라 다르다).
		assertThat(sampleProductIds(categoryId))
			.containsExactlyElementsOf(ids.stream().sorted(Comparator.comparing(UUID::toString)).toList());
	}

	@Test
	@DisplayName("ROC-123: 분위수는 선형 보간이다(표본 6개 → 위치 1.25·2.5·3.75)")
	void percentilesInterpolateLinearly() throws Exception {
		int categoryId = leafCategory("g");
		for (int price : new int[] { 1500, 1000, 1400, 1100, 1300, 1200 }) {
			existing(categoryId, price, 100, "g");
		}

		Map<String, Object> body = priceStats(categoryId);

		assertThat(body).containsEntry("status", "ok")
			.containsEntry("sampleCount", 6)
			.containsEntry("medianPrice", 1250)
			.containsEntry("p25Price", 1125)
			.containsEntry("p75Price", 1375);
	}

	@Test
	@DisplayName("ROC-123: 100g당 가격은 반올림하지 않고 계산하고, 마지막 값만 0.5에서 올린다(1000.5 → 1001)")
	void roundsHalfUpOnlyAtTheEnd() throws Exception {
		int categoryId = leafCategory("g");
		// 100g당: 900, 950, 1000.5, 1100, 1200. double precision의 round()는 1000.5를 짝수 쪽(1000)으로 보낸다.
		existing(categoryId, 900, 100, "g");
		existing(categoryId, 950, 100, "g");
		existing(categoryId, 2001, 200, "g");
		existing(categoryId, 1100, 100, "g");
		existing(categoryId, 1200, 100, "g");

		Map<String, Object> body = priceStats(categoryId);

		assertThat(body).containsEntry("medianPrice", 1001).containsEntry("p25Price", 950).containsEntry("p75Price", 1100);
	}

	@Test
	@DisplayName("ROC-123: ml 카테고리는 100ml당 가격이고 응답 amountUnit은 ml이다")
	void mlCategoryReportsMl() throws Exception {
		int categoryId = leafCategory("ml");
		for (int price : new int[] { 1000, 2000, 3000, 4000, 5000 }) {
			existing(categoryId, price, 500, "ml");
		}

		Map<String, Object> body = priceStats(categoryId);

		assertThat(body).containsEntry("status", "ok")
			.containsEntry("medianPrice", 600)
			.containsEntry("amountUnit", "ml");
	}

	@Test
	@DisplayName("ROC-123: 표본이 5개 미만이면 insufficient, 가격 세 개는 null(키는 있음), sampleCount와 표본 목록은 채운다")
	void fewerThanFiveIsInsufficient() throws Exception {
		int categoryId = leafCategory("g");
		List<UUID> ids = new ArrayList<>();
		for (int price : new int[] { 1000, 2000, 3000, 4000 }) {
			ids.add(existing(categoryId, price, 100, "g"));
		}

		Map<String, Object> body = priceStats(categoryId);

		assertThat(body.keySet()).containsExactlyElementsOf(RESPONSE_FIELDS);
		assertThat(body).containsEntry("status", "insufficient")
			.containsEntry("sampleCount", 4)
			.containsEntry("medianPrice", null)
			.containsEntry("p25Price", null)
			.containsEntry("p75Price", null)
			.containsEntry("methodVersion", METHOD_VERSION);
		assertThat(latestRow(categoryId)).containsEntry("avgPrice", null)
			.containsEntry("refLowPrice", null)
			.containsEntry("refHighPrice", null);
		assertThat(sampleProductIds(categoryId)).containsExactlyInAnyOrderElementsOf(ids);
	}

	@Test
	@DisplayName("ROC-123: 표본이 정확히 5개면 ok다(경계)")
	void exactlyFiveIsOk() throws Exception {
		int categoryId = leafCategory("g");
		for (int price : new int[] { 1000, 2000, 3000, 4000, 5000 }) {
			existing(categoryId, price, 100, "g");
		}

		assertThat(priceStats(categoryId)).containsEntry("status", "ok")
			.containsEntry("sampleCount", 5)
			.containsEntry("medianPrice", 3000)
			.containsEntry("p25Price", 2000)
			.containsEntry("p75Price", 4000);
	}

	@Test
	@DisplayName("ROC-123: 기존 상품이 하나도 없는 카테고리(적재 전·적재 실패)는 insufficient, sampleCount 0이다")
	void emptyCategoryIsInsufficientZero() throws Exception {
		int categoryId = leafCategory("g");

		Map<String, Object> body = priceStats(categoryId);

		assertThat(body).containsEntry("status", "insufficient")
			.containsEntry("sampleCount", 0)
			.containsEntry("medianPrice", null)
			.containsEntry("p25Price", null)
			.containsEntry("p75Price", null);
		assertThat(sampleProductIds(categoryId)).isEmpty();
	}

	@Test
	@DisplayName("ROC-123: 내린(hidden) 기존 상품, 기업 테스트 상품(upcoming), 중량 NULL, 단위 불일치 상품은 표본에서 빠진다")
	void excludesNonSampleProducts() throws Exception {
		int categoryId = leafCategory("g");
		List<UUID> sample = new ArrayList<>();
		for (int price : new int[] { 1000, 2000, 3000, 4000, 5000 }) {
			sample.add(existing(categoryId, price, 100, "g"));
		}
		// 아래 넷이 표본에 들어가면 중앙값이 3000에서 바뀐다.
		hide(existing(categoryId, 9000, 100, "g"));
		upcoming(categoryId, 9000, 100, "g");
		existingWithoutAmount(categoryId, 9000);
		existing(categoryId, 9000, 100, "ml");

		Map<String, Object> body = priceStats(categoryId);

		assertThat(body).containsEntry("status", "ok")
			.containsEntry("sampleCount", 5)
			.containsEntry("medianPrice", 3000)
			.containsEntry("p75Price", 4000);
		assertThat(sampleProductIds(categoryId)).containsExactlyInAnyOrderElementsOf(sample);
	}

	@Test
	@DisplayName("ROC-123: 기존 상품이 모두 중량 NULL이거나 단위가 달라 빠지면 insufficient, sampleCount 0이다")
	void allExcludedIsInsufficientZero() throws Exception {
		int noAmount = leafCategory("g");
		int unitMismatch = leafCategory("ml");
		for (int i = 0; i < 5; i++) {
			existingWithoutAmount(noAmount, 1000 + i);
			existing(unitMismatch, 1000 + i, 100, "g");
		}

		assertThat(priceStats(noAmount)).containsEntry("status", "insufficient")
			.containsEntry("sampleCount", 0)
			.containsEntry("medianPrice", null);
		assertThat(priceStats(unitMismatch)).containsEntry("status", "insufficient")
			.containsEntry("sampleCount", 0)
			.containsEntry("medianPrice", null);
	}

	@Test
	@DisplayName("ROC-123: 계산 결과가 가장 최근 행과 같으면 새 행을 넣지 않고 그 행(그 computedAt)을 그대로 준다")
	void reusesLatestRowWhenNothingChanged() throws Exception {
		int categoryId = leafCategory("g");
		for (int price : new int[] { 1000, 2000, 3000, 4000, 5000 }) {
			existing(categoryId, price, 100, "g");
		}

		Map<String, Object> first = priceStats(categoryId);
		Map<String, Object> second = priceStats(categoryId);

		assertThat(second).isEqualTo(first);
		assertThat(rowCount(categoryId)).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-123: 기존 상품이 추가돼 결과가 달라지면 새 행을 넣고, 이전 행은 지우지 않는다")
	void recomputesWhenExistingProductAdded() throws Exception {
		int categoryId = leafCategory("g");
		for (int price : new int[] { 1000, 2000, 3000, 4000 }) {
			existing(categoryId, price, 100, "g");
		}
		Map<String, Object> before = priceStats(categoryId);

		existing(categoryId, 5000, 100, "g");
		Map<String, Object> after = priceStats(categoryId);

		assertThat(before).containsEntry("status", "insufficient").containsEntry("sampleCount", 4);
		assertThat(after).containsEntry("status", "ok").containsEntry("sampleCount", 5).containsEntry("medianPrice", 3000);
		assertThat(Instant.parse((String) after.get("computedAt")))
			.isAfter(Instant.parse((String) before.get("computedAt")));
		assertThat(rowCount(categoryId)).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-123: 기존 상품을 내리면 결과가 달라져 새 행을 넣는다")
	void recomputesWhenExistingProductChanged() throws Exception {
		int categoryId = leafCategory("g");
		List<UUID> ids = new ArrayList<>();
		for (int price : new int[] { 1000, 2000, 3000, 4000, 5000 }) {
			ids.add(existing(categoryId, price, 100, "g"));
		}
		assertThat(priceStats(categoryId)).containsEntry("status", "ok");

		hide(ids.get(4));
		Map<String, Object> after = priceStats(categoryId);

		assertThat(after).containsEntry("status", "insufficient").containsEntry("sampleCount", 4);
		assertThat(rowCount(categoryId)).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-123: 기업 테스트 상품(upcoming)이 진열돼도 표본이 아니라 결과가 같아 새 행을 넣지 않는다")
	void upcomingProductDoesNotTriggerRecompute() throws Exception {
		int categoryId = leafCategory("g");
		for (int price : new int[] { 1000, 2000, 3000, 4000, 5000 }) {
			existing(categoryId, price, 100, "g");
		}
		Map<String, Object> before = priceStats(categoryId);

		upcoming(categoryId, 9000, 100, "g");

		assertThat(priceStats(categoryId)).isEqualTo(before);
		assertThat(rowCount(categoryId)).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-123: 가장 최근 행의 methodVersion이 지금 산식과 다르면 새 행을 넣는다")
	void recomputesWhenMethodVersionDiffers() throws Exception {
		int categoryId = leafCategory("g");
		for (int price : new int[] { 1000, 2000, 3000, 4000, 5000 }) {
			existing(categoryId, price, 100, "g");
		}
		// 표본 상품을 넣은 뒤에 계산한 다른 산식의 행(표본이 바뀌지 않았어도 산식이 다르면 다시 계산해야 한다).
		insertStat(UUID.randomUUID(), categoryId, 5, 9999, "v0-unit-avg", "clock_timestamp()");

		Map<String, Object> body = priceStats(categoryId);

		assertThat(body).containsEntry("methodVersion", METHOD_VERSION).containsEntry("medianPrice", 3000);
		assertThat(rowCount(categoryId)).isEqualTo(2);
		// 새 행이 가장 최근 행이 되어 다음 조회는 다시 계산하지 않는다.
		assertThat(priceStats(categoryId)).isEqualTo(body);
		assertThat(rowCount(categoryId)).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-123: computedAt이 같은 행이 둘이면 id가 큰 행을 현재 값으로 고른다")
	void picksLargerIdWhenComputedAtTies() throws Exception {
		int categoryId = leafCategory("g");
		// 한 문장으로 넣어 computedAt(now())이 같다. id가 큰 행만 지금 계산 결과(상품 없음 → insufficient 0)와 같다.
		// id가 작은 행을 고르면 결과가 달라 새 행이 생긴다.
		UUID larger = UUID.fromString("ffffffff-0000-0000-0000-000000000001");
		this.jdbc.update("""
				insert into "categoryPriceStat" (id, "categoryId", "sampleCount", "medianPrice", "refLowPrice",
				  "refHighPrice", "avgPrice", "sampleProductIds", "methodVersion", status, "computedAt")
				values ('00000000-0000-0000-0000-000000000001', ?, 9, 2222, 2222, 2222, 2222, '{}', ?, 'ok', now()),
				       (?, ?, 0, null, null, null, null, '{}', ?, 'insufficient', now())
				""", categoryId, METHOD_VERSION, larger, categoryId, METHOD_VERSION);
		Timestamp computedAt = this.jdbc.queryForObject(
				"select \"computedAt\" from \"categoryPriceStat\" where id = ?", Timestamp.class, larger);

		Map<String, Object> body = priceStats(categoryId);

		assertThat(body).containsEntry("status", "insufficient").containsEntry("sampleCount", 0);
		assertThat(Instant.parse((String) body.get("computedAt"))).isEqualTo(computedAt.toInstant());
		assertThat(rowCount(categoryId)).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-123: 시각을 바꾸지 않고 기존 상품을 추가해도(옛 createdAt·updatedAt) 다음 조회에 반영된다")
	void reflectsProductAddedWithOldTimestamps() throws Exception {
		int categoryId = leafCategory("g");
		for (int price : new int[] { 1000, 2000, 3000, 4000 }) {
			existing(categoryId, price, 100, "g");
		}
		assertThat(priceStats(categoryId)).containsEntry("status", "insufficient");

		UUID added = existing(categoryId, 5000, 100, "g");
		this.jdbc.update("""
				update product set "createdAt" = '2000-01-01T00:00:00Z', "updatedAt" = '2000-01-01T00:00:00Z',
				  "listedAt" = '2000-01-01T00:00:00Z' where id = ?
				""", added);

		assertThat(priceStats(categoryId)).containsEntry("status", "ok")
			.containsEntry("sampleCount", 5)
			.containsEntry("medianPrice", 3000);
		assertThat(sampleProductIds(categoryId)).contains(added);
		assertThat(rowCount(categoryId)).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-123: 기존 상품 행을 지우면 다음 조회에 반영된다")
	void reflectsDeletedProduct() throws Exception {
		int categoryId = leafCategory("g");
		List<UUID> ids = new ArrayList<>();
		for (int price : new int[] { 1000, 2000, 3000, 4000, 5000 }) {
			ids.add(existing(categoryId, price, 100, "g"));
		}
		assertThat(priceStats(categoryId)).containsEntry("status", "ok");

		this.jdbc.update("delete from product where id = ?", ids.get(0));

		assertThat(priceStats(categoryId)).containsEntry("status", "insufficient").containsEntry("sampleCount", 4);
		assertThat(sampleProductIds(categoryId)).doesNotContain(ids.get(0));
		assertThat(rowCount(categoryId)).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-123: 기존 상품을 다른 카테고리로 옮기면(updatedAt 그대로) 두 카테고리 모두 다음 조회에 반영된다")
	void reflectsProductMovedBetweenCategories() throws Exception {
		int from = leafCategory("g");
		int to = leafCategory("g");
		List<UUID> ids = new ArrayList<>();
		for (int price : new int[] { 1000, 2000, 3000, 4000, 5000 }) {
			ids.add(existing(from, price, 100, "g"));
		}
		for (int price : new int[] { 1000, 2000, 3000, 4000 }) {
			existing(to, price, 100, "g");
		}
		assertThat(priceStats(from)).containsEntry("status", "ok");
		assertThat(priceStats(to)).containsEntry("status", "insufficient");

		this.jdbc.update("update product set \"categoryId\" = ? where id = ?", to, ids.get(4));

		assertThat(priceStats(from)).containsEntry("status", "insufficient").containsEntry("sampleCount", 4);
		assertThat(priceStats(to)).containsEntry("status", "ok").containsEntry("sampleCount", 5);
		assertThat(rowCount(from)).isEqualTo(2);
		assertThat(rowCount(to)).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-123: 카테고리 단위(amountUnit)를 바꾸면 다음 조회에 반영된다")
	void reflectsCategoryUnitChange() throws Exception {
		int categoryId = leafCategory("g");
		for (int price : new int[] { 1000, 2000, 3000, 4000, 5000 }) {
			existing(categoryId, price, 100, "g");
		}
		assertThat(priceStats(categoryId)).containsEntry("status", "ok").containsEntry("amountUnit", "g");

		this.jdbc.update("update category set \"amountUnit\" = 'ml' where id = ?", categoryId);

		assertThat(priceStats(categoryId)).containsEntry("status", "insufficient")
			.containsEntry("sampleCount", 0)
			.containsEntry("amountUnit", "ml");
		assertThat(rowCount(categoryId)).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-123: 평균은 상품마다 반올림하지 않은 100g당 가격으로 낸다(1000.4×4, 1002 → 1001, 먼저 반올림하면 1000)")
	void averagesUnroundedPer100Prices() throws Exception {
		int categoryId = leafCategory("g");
		for (int i = 0; i < 4; i++) {
			existing(categoryId, 5002, 500, "g");
		}
		existing(categoryId, 1002, 100, "g");

		assertThat(priceStats(categoryId)).containsEntry("status", "ok").containsEntry("medianPrice", 1000);
		assertThat(latestRow(categoryId)).containsEntry("avgPrice", 1001);
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "abc", "1.5", "2147483648", "0x10", "+5", "５", " 5" })
	@DisplayName("ROC-123: categoryId가 int 범위의 ASCII 10진 정수가 아니면 400 INVALID_INPUT, details.fields categoryId")
	void malformedCategoryIdIsInvalidInput(String categoryId) throws Exception {
		MvcResult result = this.mvc.perform(asCompany("/api/v1/categories/" + categoryId + "/price-stats")).andReturn();

		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(400);
		assertThat((String) JsonPath.read(body(result), "$.error.code")).isEqualTo("INVALID_INPUT");
		assertThat((String) JsonPath.read(body(result), "$.error.details.fields[0].field")).isEqualTo("categoryId");
		assertThat((String) JsonPath.read(body(result), "$.error.details.fields[0].reason"))
			.isEqualTo("카테고리 ID는 정수로 입력해 주세요.");
	}

	@Test
	@DisplayName("ROC-123: 없는 카테고리는 404 NOT_FOUND이고 통계 행을 만들지 않는다")
	void unknownCategoryIsNotFound() throws Exception {
		int missing = this.jdbc.queryForObject("select coalesce(max(id), 0) + 1000 from category", Integer.class);

		// 음수는 형식이 맞는 정수라(장보기 목록 categoryId와 같음) 없는 카테고리로 404다.
		for (String id : new String[] { String.valueOf(missing), "-1" }) {
			MvcResult result = this.mvc.perform(asCompany("/api/v1/categories/" + id + "/price-stats")).andReturn();

			assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(404);
			assertThat((String) JsonPath.read(body(result), "$.error.code")).isEqualTo("NOT_FOUND");
		}
	}

	@Test
	@DisplayName("ROC-123: 세부 카테고리(depth 3)가 아니면 400 NOT_LEAF_CATEGORY(명세 #10 오류 표)이고 통계 행을 만들지 않는다")
	void nonLeafCategoryIsNotLeafCategory() throws Exception {
		int top = category(null, 1, "g");
		int middle = category(top, 2, "g");

		for (int categoryId : new int[] { top, middle }) {
			MvcResult result = this.mvc.perform(asCompany("/api/v1/categories/" + categoryId + "/price-stats"))
				.andReturn();

			assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(400);
			assertThat((String) JsonPath.read(body(result), "$.error.code")).isEqualTo("NOT_LEAF_CATEGORY");
			assertThat(rowCount(categoryId)).isZero();
		}
	}

	@Test
	@DisplayName("ROC-123: 기업만 부를 수 있다. 소비자·운영자는 403 FORBIDDEN, 비회원은 401 UNAUTHORIZED")
	void onlyCompanyCanRead() throws Exception {
		int categoryId = leafCategory("g");
		String path = "/api/v1/categories/" + categoryId + "/price-stats";

		for (AccountRole role : new AccountRole[] { AccountRole.CONSUMER, AccountRole.OPERATOR }) {
			MvcResult result = this.mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, bearer(role))).andReturn();
			assertThat(result.getResponse().getStatus()).isEqualTo(403);
			assertThat((String) JsonPath.read(body(result), "$.error.code")).isEqualTo("FORBIDDEN");
		}
		MvcResult anonymous = this.mvc.perform(get(path)).andReturn();
		assertThat(anonymous.getResponse().getStatus()).isEqualTo(401);
		assertThat((String) JsonPath.read(body(anonymous), "$.error.code")).isEqualTo("UNAUTHORIZED");
		assertThat(rowCount(categoryId)).isZero();
	}

	private Map<String, Object> priceStats(int categoryId) throws Exception {
		MvcResult result = this.mvc.perform(asCompany("/api/v1/categories/" + categoryId + "/price-stats")).andReturn();
		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(200);
		return JsonPath.read(body(result), "$");
	}

	private int leafCategory(String amountUnit) {
		int top = category(null, 1, "g");
		int middle = category(top, 2, "g");
		return category(middle, 3, amountUnit);
	}

	private int category(Integer parentCategoryId, int depth, String amountUnit) {
		return this.jdbc.queryForObject("""
				insert into category ("parentCategoryId", depth, name, "amountUnit", "naverCategoryCode") values (?, ?, ?, ?, 'T-' || gen_random_uuid()) returning id
				""", Integer.class, parentCategoryId, depth, "가격통계-" + UUID.randomUUID(), amountUnit);
	}

	/** 진열 중인 기존 상품. 시각은 DB 기본값(now())이다. */
	private UUID existing(int categoryId, int price, int totalAmount, String amountUnit) {
		return this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", name, price, "unitLabel", description,
				  "mainProductImageId", "totalAmount", "amountUnit")
				values ('existing', ?, '기존 상품', ?, '1개', '소개문', ?, ?, ?) returning id
				""", UUID.class, categoryId, price, image(), BigDecimal.valueOf(totalAmount), amountUnit);
	}

	private UUID existingWithoutAmount(int categoryId, int price) {
		return this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", name, price, "unitLabel", description,
				  "mainProductImageId")
				values ('existing', ?, '중량 없는 기존 상품', ?, '1개', '소개문', ?) returning id
				""", UUID.class, categoryId, price, image());
	}

	/** 승인돼 진열된 기업 테스트 상품(upcoming). 승인 때처럼 수정본을 거쳐 만든다. */
	private UUID upcoming(int categoryId, int price, int totalAmount, String amountUnit) {
		String loginId = "co_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		String bizRegNo = String.valueOf(1_000_000_000L + Math.floorMod(UUID.randomUUID().getMostSignificantBits(),
				9_000_000_000L));
		UUID companyId = this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash") values ('가온식품', ?, ?, 'unused')
				returning id
				""", UUID.class, bizRegNo, loginId);
		UUID draftId = this.jdbc.queryForObject("""
				insert into "productDraft" ("companyId", "entryPath") values (?, 'direct') returning id
				""", UUID.class, companyId);
		UUID imageId = image();
		UUID revisionId = this.jdbc.queryForObject("""
				insert into "productRevision" ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel",
				  "keyFeatures", description, "mainProductImageId", "totalAmount", "amountUnit")
				values (?, 1, '테스트 상품', ?, ?, '1개', '특징', '설명', ?, ?, ?) returning id
				""", UUID.class, draftId, categoryId, price, imageId, BigDecimal.valueOf(totalAmount), amountUnit);
		return this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", "companyId", name, price, "unitLabel", description,
				  "mainProductImageId", "publishedProductRevisionId", "totalAmount", "amountUnit")
				values ('upcoming', ?, ?, '테스트 상품', ?, '1개', '설명', ?, ?, ?, ?) returning id
				""", UUID.class, categoryId, companyId, price, imageId, revisionId, BigDecimal.valueOf(totalAmount),
				amountUnit);
	}

	/** 내리기(ROC-131)와 같이 status·updatedAt·hiddenAt을 같은 DB 시각으로 바꾼다. */
	private void hide(UUID productId) {
		this.jdbc.update("""
				update product set status = 'hidden', "updatedAt" = clock_timestamp(), "hiddenAt" = clock_timestamp()
				where id = ?
				""", productId);
	}

	private UUID image() {
		return this.jdbc.queryForObject("""
				insert into "productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1024) returning id
				""", UUID.class, "images/" + UUID.randomUUID() + ".png");
	}

	private void insertStat(UUID id, int categoryId, int sampleCount, int price, String methodVersion,
			String computedAtSql) {
		this.jdbc.update("""
				insert into "categoryPriceStat" (id, "categoryId", "sampleCount", "medianPrice", "refLowPrice",
				  "refHighPrice", "avgPrice", "sampleProductIds", "methodVersion", status, "computedAt")
				values (?, ?, ?, ?, ?, ?, ?, '{}', ?, 'ok', %s)
				""".formatted(computedAtSql), id, categoryId, sampleCount, price, price, price, price, methodVersion);
	}

	private Map<String, Object> latestRow(int categoryId) {
		return this.jdbc.queryForMap("""
				select status, "sampleCount", "medianPrice", "refLowPrice", "refHighPrice", "avgPrice", "methodVersion",
				  "computedAt"
				from "categoryPriceStat" where "categoryId" = ? order by "computedAt" desc, id desc limit 1
				""", categoryId);
	}

	private List<UUID> sampleProductIds(int categoryId) {
		return this.jdbc.queryForList("""
				select unnest("sampleProductIds") from "categoryPriceStat" where id = (
				  select id from "categoryPriceStat" where "categoryId" = ? order by "computedAt" desc, id desc limit 1)
				""", UUID.class, categoryId);
	}

	private int rowCount(int categoryId) {
		return this.jdbc.queryForObject("select count(*) from \"categoryPriceStat\" where \"categoryId\" = ?",
				Integer.class, categoryId);
	}

	private MockHttpServletRequestBuilder asCompany(String path) {
		return get(path).header(HttpHeaders.AUTHORIZATION, bearer(AccountRole.COMPANY));
	}

	private String bearer(AccountRole role) {
		return "Bearer " + this.tokens.issueAccessToken(UUID.randomUUID(), role);
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

}
