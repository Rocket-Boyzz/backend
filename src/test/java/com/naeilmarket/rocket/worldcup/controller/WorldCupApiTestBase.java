package com.naeilmarket.rocket.worldcup.controller;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.common.web.RequestIdFilter;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 기업 월드컵 API 테스트(ROC-287)와 소비자 월드컵 조회·우승 결과 저장 테스트(ROC-288·289)가 함께 쓰는 요청·검증 도우미와 테스트 데이터
 * 만들기. 이 API들을 다루는 QA TC·{@code .feature}는 아직 없어 일반 통합 테스트로 쓴다(bdd-test "시나리오가 없을 때").
 *
 * <p>
 * 테스트 컨텍스트와 DB를 다른 테스트와 함께 쓰므로 기업·카테고리·상품은 테스트마다 새로 만들고 고유한 이름을 쓴다. 다른 테스트가 넣은
 * 기존 상품(existing)은 지울 수 없어서, 기존 상품을 찾는 테스트는 그 테스트만의 이름 꼬리표(tag)로 검색해 구분한다.
 */
abstract class WorldCupApiTestBase {

	protected static final Instant BASE_TIME = Instant.parse("2026-11-01T00:00:00Z");

	@Autowired
	protected MockMvc mvc;

	@Autowired
	protected JdbcTemplate jdbc;

	@Autowired
	protected JwtTokenService tokens;

	private Integer existingCategoryId;

	private UUID existingImageId;

	// ===== 요청·검증 =====

	protected MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, UUID accountId,
			AccountRole role) {
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.tokens.issueAccessToken(accountId, role));
	}

	protected static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	protected static void assertError(MvcResult result, int status, String code) throws Exception {
		assertThat(result.getResponse().getStatus()).isEqualTo(status);
		String requestId = result.getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(requestId).startsWith("req_");
		String body = body(result);
		assertThat((String) JsonPath.read(body, "$.error.code")).isEqualTo(code);
		assertThat((String) JsonPath.read(body, "$.error.message")).isEqualTo(ErrorCode.valueOf(code).message());
		assertThat((String) JsonPath.read(body, "$.error.requestId")).isEqualTo(requestId);
	}

	protected static List<String> fieldNames(MvcResult result) throws Exception {
		return JsonPath.read(body(result), "$.error.details.fields[*].field");
	}

	protected static List<String> ids(String body) {
		return JsonPath.read(body, "$.items[*].id");
	}

	// ===== 테스트 데이터 =====

	/** 기업과 그 기업의 카테고리·대표 이미지. 테스트 상품은 {@link #upcoming}으로 더한다. */
	protected Company company() {
		String loginId = "co_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		String bizRegNo = String.valueOf(ThreadLocalRandom.current().nextLong(1_000_000_000L, 10_000_000_000L));
		UUID companyId = this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash") values (?, ?, ?, 'unused')
				returning id
				""", UUID.class, "가온식품-" + UUID.randomUUID().toString().substring(0, 8), bizRegNo, loginId);
		int categoryId = category();
		String storageKey = "product-images/" + UUID.randomUUID() + ".png";
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("companyId", "imageType", "storageKey", "mimeType", "byteSize")
				values (?, 'upload', ?, 'image/png', 1024) returning id
				""", UUID.class, companyId, storageKey);
		return new Company(companyId, categoryId, imageId, storageKey);
	}

	private int category() {
		return this.jdbc.queryForObject("""
				insert into category (depth, name, "naverCategoryCode") values (1, ?, 'T-' || gen_random_uuid()) returning id
				""", Integer.class, "카테고리-" + UUID.randomUUID());
	}

	/** 진열 중인 자사 테스트 상품(승인된 등록 건·수정본과 함께). */
	protected UUID upcoming(Company company, String name, int secondsAfterBase) {
		return insertUpcoming(company, UUID.randomUUID(), name, secondsAfterBase, false);
	}

	/** 진열 중인 자사 테스트 상품을 지정한 id로 만든다. id 순서에 기대는 정렬 테스트에서 쓴다. */
	protected UUID upcomingWithId(Company company, UUID productId, String name, int secondsAfterBase) {
		return insertUpcoming(company, productId, name, secondsAfterBase, false);
	}

	/** 내린(hidden) 자사 테스트 상품. */
	protected UUID hiddenUpcoming(Company company, String name) {
		return insertUpcoming(company, UUID.randomUUID(), name, 0, true);
	}

	private UUID insertUpcoming(Company company, UUID productId, String name, int secondsAfterBase, boolean hidden) {
		Instant listedAt = BASE_TIME.plusSeconds(secondsAfterBase);
		UUID draftId = this.jdbc.queryForObject("""
				insert into "productDraft" ("companyId", "entryPath") values (?, 'direct') returning id
				""", UUID.class, company.id());
		UUID revisionId = this.jdbc.queryForObject("""
				insert into "productRevision"
				  ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel", "keyFeatures",
				   keywords, description, "mainProductImageId")
				values (?, 1, ?, ?, 3000, '120g', '간편 조리', array['키워드'], '기업이 쓴 상품 설명', ?) returning id
				""", UUID.class, draftId, name, company.categoryId(), company.imageId());
		this.jdbc.update("""
				insert into product (id, "productType", "categoryId", "companyId", name, price, "unitLabel",
				  description, keywords, "mainProductImageId", "publishedProductRevisionId", status, "listedAt",
				  "hiddenAt")
				values (?, 'upcoming', ?, ?, ?, 3000, '120g', '기업이 쓴 상품 설명', array['키워드'], ?, ?, ?, ?, ?)
				""", productId, company.categoryId(), company.id(), name, company.imageId(), revisionId,
				hidden ? "hidden" : "listed", OffsetDateTime.ofInstant(listedAt, ZoneOffset.UTC),
				hidden ? Timestamp.from(listedAt.plusSeconds(1)) : null);
		this.jdbc.update("""
				update "productDraft" set status = 'approved', "latestProductRevisionId" = ?, "productId" = ?
				where id = ?
				""", revisionId, productId, draftId);
		return productId;
	}

	/** 진열 중인 기존 상품(existing, 기업과 연결되지 않음). */
	protected UUID existing(String name, int secondsAfterBase) {
		return insertExisting(name, secondsAfterBase, "listed", null);
	}

	/** 지정한 카테고리의 진열 중인 기존 상품. 카테고리 필터 테스트에서 쓴다. */
	protected UUID existingIn(int categoryId, String name, int secondsAfterBase) {
		return insertExisting(name, secondsAfterBase, "listed", categoryId);
	}

	/** 내린 기존 상품. */
	protected UUID hiddenExisting(String name) {
		return insertExisting(name, 0, "hidden", null);
	}

	/**
	 * 대분류 아래 중분류 A·B, A 아래 세부 A1·A2, B 아래 세부 B1을 만들고, 비교용으로 다른 대분류의 세부 카테고리도 하나 만든다
	 * (ROC-312 카테고리 필터 테스트).
	 */
	protected CategoryTree categoryTree() {
		int top = category();
		int middleA = childCategory(top, 2);
		int middleB = childCategory(top, 2);
		int otherMiddle = childCategory(category(), 2);
		return new CategoryTree(top, middleA, middleB, childCategory(middleA, 3), childCategory(middleA, 3),
				childCategory(middleB, 3), childCategory(otherMiddle, 3));
	}

	private int childCategory(int parentCategoryId, int depth) {
		return this.jdbc.queryForObject("""
				insert into category ("parentCategoryId", depth, name, "naverCategoryCode")
				values (?, ?, ?, 'T-' || gen_random_uuid()) returning id
				""", Integer.class, parentCategoryId, depth, "카테고리-" + UUID.randomUUID());
	}

	protected String existingStorageKey(UUID productId) {
		return this.jdbc.queryForObject("""
				select i."storageKey" from product p join "productImage" i on i.id = p."mainProductImageId" where p.id = ?
				""", String.class, productId);
	}

	private UUID insertExisting(String name, int secondsAfterBase, String status, Integer categoryId) {
		if (this.existingCategoryId == null) {
			this.existingCategoryId = category();
			this.existingImageId = this.jdbc.queryForObject("""
					insert into "productImage" ("imageType", "storageKey", "mimeType", "byteSize")
					values ('internal', ?, 'image/png', 1) returning id
					""", UUID.class, "product-images/" + UUID.randomUUID() + ".png");
		}
		Instant listedAt = BASE_TIME.plusSeconds(secondsAfterBase);
		// 내린 상품은 내린 시각이 있어야 한다(V6 CHECK product_hiddenAt_check).
		return this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", name, price, "unitLabel", description,
				  "mainProductImageId", status, "listedAt", "hiddenAt")
				values ('existing', ?, ?, 4500, '1개', '설명', ?, ?, ?, ?) returning id
				""", UUID.class, (categoryId != null) ? categoryId : this.existingCategoryId, name,
				this.existingImageId, status,
				OffsetDateTime.ofInstant(listedAt, ZoneOffset.UTC),
				"hidden".equals(status) ? OffsetDateTime.ofInstant(listedAt.plusSeconds(1), ZoneOffset.UTC) : null);
	}

	/** 기업의 진행 중 월드컵(후보 없음). */
	protected UUID worldCup(Company company, String title, int secondsAfterBase) {
		return insertWorldCup(company.id(), title, "open", BASE_TIME.plusSeconds(secondsAfterBase), null);
	}

	/** 기업의 닫힌 월드컵(후보 없음). */
	protected UUID closedWorldCup(Company company, String title, int secondsAfterBase, Instant closedAt) {
		return insertWorldCup(company.id(), title, "closed", BASE_TIME.plusSeconds(secondsAfterBase), closedAt);
	}

	/** 운영자 월드컵(기업 없음). */
	protected UUID operatorWorldCup(String title, int secondsAfterBase) {
		return insertWorldCup(null, title, "open", BASE_TIME.plusSeconds(secondsAfterBase), null);
	}

	private UUID insertWorldCup(UUID companyId, String title, String status, Instant createdAt, Instant closedAt) {
		return this.jdbc.queryForObject("""
				insert into "worldCup" (title, "organizerType", "companyId", status, "createdAt", "closedAt")
				values (?, ?, ?, ?, ?, ?) returning id
				""", UUID.class, title, (companyId != null) ? "company" : "operator", companyId, status,
				OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC),
				(closedAt != null) ? OffsetDateTime.ofInstant(closedAt, ZoneOffset.UTC) : null);
	}

	/** 기업의 진행 중 월드컵을 지정한 시각에 만든다(후보 없음). 시각이 정렬 키라 정렬 테스트에서 쓴다. */
	protected UUID worldCupCreatedAt(Company company, String title, Instant createdAt) {
		return insertWorldCup(company.id(), title, "open", createdAt, null);
	}

	/** 기업의 닫힌 월드컵을 지정한 시각에 만든다(후보 없음). 닫은 시각은 만든 시각 1초 뒤다. */
	protected UUID closedWorldCupCreatedAt(Company company, String title, Instant createdAt) {
		return insertWorldCup(company.id(), title, "closed", createdAt, createdAt.plusSeconds(1));
	}

	/**
	 * 후보 8개(자사 테스트 상품)를 월드컵에 더한다. 후보 이름은 {@code 후보-n-}으로 시작한다.
	 * @return 후보 상품 id(만든 순서)
	 */
	protected List<UUID> addEightCandidates(Company company, UUID worldCupId) {
		List<UUID> products = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			UUID productId = upcoming(company, "후보-" + i + "-" + UUID.randomUUID(), i);
			addCandidate(worldCupId, productId);
			products.add(productId);
		}
		return products;
	}

	/** 지금 진행 중인 월드컵을 모두 닫는다. 소비자 목록 테스트가 다른 테스트가 남긴 월드컵과 섞이지 않게 한다. */
	protected void closeAllOpenWorldCups() {
		this.jdbc.update("update \"worldCup\" set status = 'closed', \"closedAt\" = now() where status = 'open'");
	}

	/** 활동 중인 소비자(30대 남성). 토큰은 {@link #as}로 만든다. */
	protected UUID consumer() {
		return this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender) values (?, '30대', '남') returning id
				""", UUID.class, "소비자-" + UUID.randomUUID());
	}

	protected void addCandidate(UUID worldCupId, UUID productId) {
		this.jdbc.update("""
				insert into "worldCupCandidate" ("worldCupId", "productId") values (?, ?)
				""", worldCupId, productId);
	}

	/** 소비자 한 명이 이 월드컵에서 우승 상품(후보여야 함)을 고른 결과 한 건. */
	protected void addResult(UUID worldCupId, UUID winnerProductId) {
		UUID consumerId = this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender) values (?, '20대', '여') returning id
				""", UUID.class, "소비자-" + UUID.randomUUID());
		this.jdbc.update("""
				insert into "worldCupResult" (id, "worldCupId", "consumerId", "winnerProductId", "ageGroup", gender, "occurredAt")
				values (?, ?, ?, ?, '20대', '여', now())
				""", UUID.randomUUID(), worldCupId, consumerId, winnerProductId);
	}

	/** 지정한 소비자가 이 월드컵에서 우승 상품(후보여야 함)을 고른 결과 한 건. 같은 소비자의 반복을 만들 때 쓴다. */
	protected void addResultBy(UUID worldCupId, UUID consumerId, UUID winnerProductId) {
		this.jdbc.update("""
				insert into "worldCupResult" (id, "worldCupId", "consumerId", "winnerProductId", "ageGroup", gender, "occurredAt")
				values (?, ?, ?, ?, '30대', '남', now())
				""", UUID.randomUUID(), worldCupId, consumerId, winnerProductId);
	}

	protected record Company(UUID id, int categoryId, UUID imageId, String storageKey) {

		/** 같은 기업의 테스트 상품을 다른 카테고리에 만들 때 쓴다. */
		Company inCategory(int categoryId) {
			return new Company(this.id, categoryId, this.imageId, this.storageKey);
		}

	}

	/** {@link #categoryTree()}가 만든 카테고리 id. */
	protected record CategoryTree(int top, int middleA, int middleB, int leafA1, int leafA2, int leafB1,
			int otherLeaf) {
	}

}
