package com.naeilmarket.rocket.productdraft.controller;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.common.web.RequestIdFilter;
import com.naeilmarket.rocket.productdraft.service.ProductDraftService;
import com.naeilmarket.rocket.productdraft.service.ProductDraftService.RevisionInput;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.IntNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 상품 등록 건 API(API 명세서 §6)를 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 * 기업·카테고리·이미지는 테스트마다 새로 넣고, 목록은 그 테스트의 기업으로만 조회해 다른 테스트 데이터와 섞이지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProductDraftApiTests {

	private static final String DRAFTS = "/api/v1/product-drafts";

	private static final String ISO_UTC = "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z$";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private ProductDraftService service;

	// ===== 생성 =====

	@Test
	@DisplayName("등록 건을 만들면 201과 id·entryPath·status(draft)·latestProductRevisionId(null)·productId(null)·createdAt을 준다")
	void createReturnsDraft() throws Exception {
		UUID companyId = insertCompany();

		MvcResult result = this.mvc.perform(as(post(DRAFTS), companyId, AccountRole.COMPANY)
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"entryPath\":\"direct\"}"))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.length()").value(6))
			.andExpect(jsonPath("$.id").isString())
			.andExpect(jsonPath("$.entryPath").value("direct"))
			.andExpect(jsonPath("$.status").value("draft"))
			.andExpect(jsonPath("$.latestProductRevisionId").isEmpty())
			.andExpect(jsonPath("$.productId").isEmpty())
			.andExpect(jsonPath("$.createdAt").value(org.hamcrest.Matchers.matchesPattern(ISO_UTC)))
			.andReturn();

		UUID draftId = UUID.fromString(JsonPath.read(body(result), "$.id"));
		Map<String, Object> row = this.jdbc.queryForMap("select * from \"productDraft\" where id = ?", draftId);
		assertThat(row).containsEntry("companyId", companyId)
			.containsEntry("entryPath", "direct")
			.containsEntry("status", "draft");
		assertThat(row.get("latestProductRevisionId")).isNull();
	}

	@Test
	@DisplayName("entryPath analysis도 만들 수 있다")
	void createWithAnalysisEntryPath() throws Exception {
		UUID companyId = insertCompany();

		this.mvc.perform(as(post(DRAFTS), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
			.content("{\"entryPath\":\"analysis\"}")).andExpect(status().isCreated())
			.andExpect(jsonPath("$.entryPath").value("analysis"));
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "{\"entryPath\":\"idea\"}", "{\"entryPath\":\"DIRECT\"}", "{\"entryPath\":\"\"}",
			"{\"entryPath\":null}", "{}" })
	@DisplayName("entryPath가 analysis·direct가 아니거나 없으면 400 INVALID_ENTRY_PATH이고 등록 건이 생기지 않는다")
	void invalidEntryPath(String requestBody) throws Exception {
		UUID companyId = insertCompany();

		MvcResult result = this.mvc
			.perform(as(post(DRAFTS), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content(requestBody))
			.andReturn();

		assertError(result, 400, ErrorCode.INVALID_ENTRY_PATH);
		assertThat(countDrafts(companyId)).isZero();
	}

	@Test
	@DisplayName("본문 없이 만들면 400 INVALID_ENTRY_PATH다")
	void createWithoutBody() throws Exception {
		UUID companyId = insertCompany();

		assertError(this.mvc.perform(as(post(DRAFTS), companyId, AccountRole.COMPANY)).andReturn(), 400,
				ErrorCode.INVALID_ENTRY_PATH);
	}

	// ===== 수정본 저장 =====

	@Test
	@DisplayName("수정본을 저장할 때마다 revisionNo 1·2·3의 새 행이 생기고 기존 행은 바뀌지 않으며 등록 건이 최신 수정본을 가리킨다")
	void revisionsAreAppended() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		List<String> ids = new ArrayList<>();
		for (int i = 1; i <= 3; i++) {
			Map<String, Object> body = validRevision(f);
			body.put("name", "그래놀라바 " + i);
			body.put("price", 1000 * i);
			MvcResult result = saveRevision(f.companyId(), draftId, body).andReturn();
			assertThat(result.getResponse().getStatus()).isEqualTo(201);
			assertThat((Integer) JsonPath.read(body(result), "$.revisionNo")).isEqualTo(i);
			ids.add(JsonPath.read(body(result), "$.id"));
		}

		List<Map<String, Object>> rows = this.jdbc.queryForList("""
				select id, "revisionNo", name, price, "createdAt" from "productRevision"
				where "productDraftId" = ? order by "revisionNo"
				""", draftId);
		assertThat(rows).hasSize(3);
		for (int i = 0; i < 3; i++) {
			assertThat(rows.get(i).get("id")).hasToString(ids.get(i));
			assertThat(rows.get(i)).containsEntry("revisionNo", i + 1)
				.containsEntry("name", "그래놀라바 " + (i + 1))
				.containsEntry("price", 1000 * (i + 1));
		}
		Map<String, Object> draft = this.jdbc
			.queryForMap("select \"latestProductRevisionId\", \"updatedAt\" from \"productDraft\" where id = ?", draftId);
		assertThat(draft.get("latestProductRevisionId")).hasToString(ids.get(2));
		assertThat(draft.get("updatedAt")).isEqualTo(rows.get(2).get("createdAt"));
	}

	@Test
	@DisplayName("수정본 저장 응답은 201 id·revisionNo·productCheck·createdAt이고, 금지어가 없으면 productCheck는 pass·hits []이며 검사 행이 남는다")
	void revisionResponseShape() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		MvcResult result = saveRevision(f.companyId(), draftId, validRevision(f)).andExpect(status().isCreated())
			.andExpect(jsonPath("$.length()").value(4))
			.andExpect(jsonPath("$.id").isString())
			.andExpect(jsonPath("$.revisionNo").value(1))
			.andExpect(jsonPath("$.productCheck.length()").value(3))
			.andExpect(jsonPath("$.productCheck.result").value("pass"))
			.andExpect(jsonPath("$.productCheck.hits").isArray())
			.andExpect(jsonPath("$.productCheck.hits.length()").value(0))
			.andExpect(jsonPath("$.productCheck.checkedAt").value(org.hamcrest.Matchers.matchesPattern(ISO_UTC)))
			.andExpect(jsonPath("$.createdAt").value(org.hamcrest.Matchers.matchesPattern(ISO_UTC)))
			.andReturn();

		UUID revisionId = UUID.fromString(JsonPath.read(body(result), "$.id"));
		List<Map<String, Object>> rows = this.jdbc.queryForList(
				"select result, hits::text as hits, \"checkedAt\" from \"productCheck\" where \"productRevisionId\" = ?",
				revisionId);
		assertThat(rows).singleElement().satisfies((row) -> {
			assertThat(row).containsEntry("result", "pass").containsEntry("hits", "[]");
			assertThat(((Timestamp) row.get("checkedAt")).toInstant())
				.isEqualTo(Instant.parse(JsonPath.read(body(result), "$.productCheck.checkedAt")));
		});
	}

	@Test
	@DisplayName("금지어가 있어도 수정본은 201로 저장되고 productCheck는 fail, hits는 필드·start 순의 text·field·start·end다(DB 행도 같다)")
	void revisionWithBannedTermsIsSavedAsFail() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());
		Map<String, Object> revision = validRevision(f);
		revision.put("name", "신라면 맛 컵");
		revision.put("keyFeatures", "cj 제일 스타일, CJK 폰트");
		revision.put("description", "진짜 신 라 면 맛");
		revision.put("keywords", List.of("간식", "농심"));
		revision.put("unitLabel", "120g 농심");

		MvcResult result = saveRevision(f.companyId(), draftId, revision).andExpect(status().isCreated())
			.andExpect(jsonPath("$.revisionNo").value(1))
			.andExpect(jsonPath("$.productCheck.result").value("fail"))
			.andExpect(jsonPath("$.productCheck.hits.length()").value(5))
			.andExpect(jsonPath("$.productCheck.hits[0].length()").value(4))
			.andExpect(jsonPath("$.productCheck.hits[0].text").value("신라면"))
			.andExpect(jsonPath("$.productCheck.hits[0].field").value("name"))
			.andExpect(jsonPath("$.productCheck.hits[0].start").value(0))
			.andExpect(jsonPath("$.productCheck.hits[0].end").value(3))
			.andExpect(jsonPath("$.productCheck.hits[1].text").value("cj"))
			.andExpect(jsonPath("$.productCheck.hits[1].field").value("keyFeatures"))
			.andExpect(jsonPath("$.productCheck.hits[1].start").value(0))
			.andExpect(jsonPath("$.productCheck.hits[1].end").value(2))
			.andExpect(jsonPath("$.productCheck.hits[2].text").value("신 라 면"))
			.andExpect(jsonPath("$.productCheck.hits[2].field").value("description"))
			.andExpect(jsonPath("$.productCheck.hits[2].start").value(3))
			.andExpect(jsonPath("$.productCheck.hits[2].end").value(8))
			.andExpect(jsonPath("$.productCheck.hits[3].text").value("농심"))
			.andExpect(jsonPath("$.productCheck.hits[3].field").value("keywords[1]"))
			.andExpect(jsonPath("$.productCheck.hits[3].start").value(0))
			.andExpect(jsonPath("$.productCheck.hits[3].end").value(2))
			.andExpect(jsonPath("$.productCheck.hits[4].text").value("농심"))
			.andExpect(jsonPath("$.productCheck.hits[4].field").value("unitLabel"))
			.andExpect(jsonPath("$.productCheck.hits[4].start").value(5))
			.andExpect(jsonPath("$.productCheck.hits[4].end").value(7))
			.andReturn();

		UUID revisionId = UUID.fromString(JsonPath.read(body(result), "$.id"));
		assertThat(countRevisions(draftId)).isEqualTo(1);
		Map<String, Object> row = this.jdbc.queryForMap(
				"select result, hits::text as hits from \"productCheck\" where \"productRevisionId\" = ?", revisionId);
		assertThat(row).containsEntry("result", "fail");
		String hits = (String) row.get("hits");
		// 검사 순서: name → keyFeatures → description → keywords[i] → unitLabel(ROC-172, 공통 ADR-033)
		assertThat(JsonPath.<List<String>>read(hits, "$[*].field")).containsExactly("name", "keyFeatures",
				"description", "keywords[1]", "unitLabel");
		assertThat(JsonPath.<List<Integer>>read(hits, "$[*].start")).containsExactly(0, 0, 3, 0, 5);
		assertThat(JsonPath.<List<Integer>>read(hits, "$[*].end")).containsExactly(3, 2, 8, 2, 7);
		assertThat(JsonPath.<List<String>>read(hits, "$[*].text")).containsExactly("신라면", "cj", "신 라 면", "농심",
				"농심");

		detail(f.companyId(), draftId).andExpect(status().isOk())
			.andExpect(jsonPath("$.latestProductCheck.result").value("fail"))
			.andExpect(jsonPath("$.latestProductCheck.hits.length()").value(5))
			.andExpect(jsonPath("$.latestProductCheck.hits[1].field").value("keyFeatures"))
			.andExpect(jsonPath("$.latestProductCheck.hits[3].field").value("keywords[1]"));
	}

	@Test
	@DisplayName("고친 수정본을 다시 저장하면 새 수정본의 검사가 pass이고 상세 latestProductCheck도 pass다")
	void fixedRevisionPasses() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());
		Map<String, Object> banned = validRevision(f);
		banned.put("unitLabel", "농심 120g");
		saveRevision(f.companyId(), draftId, banned).andExpect(status().isCreated())
			.andExpect(jsonPath("$.productCheck.result").value("fail"))
			.andExpect(jsonPath("$.productCheck.hits[0].field").value("unitLabel"));

		saveRevision(f.companyId(), draftId, validRevision(f)).andExpect(status().isCreated())
			.andExpect(jsonPath("$.revisionNo").value(2))
			.andExpect(jsonPath("$.productCheck.result").value("pass"));

		detail(f.companyId(), draftId).andExpect(status().isOk())
			.andExpect(jsonPath("$.latestRevision.revisionNo").value(2))
			.andExpect(jsonPath("$.latestProductCheck.result").value("pass"))
			.andExpect(jsonPath("$.latestProductCheck.hits.length()").value(0));
	}

	@Test
	@DisplayName("필수값이 여러 개 빠지면(공백 문자열 포함) 400 REQUIRED_FIELD_MISSING이고 빠진 항목을 모두 details.fields로 준다")
	void reportsAllMissingFields() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		MvcResult empty = saveRevision(f.companyId(), draftId, new HashMap<>()).andReturn();
		assertError(empty, 400, ErrorCode.REQUIRED_FIELD_MISSING);
		assertThat(fieldNames(empty)).containsExactly("name", "categoryId", "price", "totalAmount", "unitLabel",
				"keyFeatures", "description", "mainProductImageId");

		Map<String, Object> blanks = validRevision(f);
		blanks.put("name", "   ");
		blanks.put("unitLabel", "");
		blanks.put("keyFeatures", "\n\t");
		blanks.put("description", "　 ");
		blanks.remove("price");
		MvcResult partial = saveRevision(f.companyId(), draftId, blanks).andReturn();
		assertError(partial, 400, ErrorCode.REQUIRED_FIELD_MISSING);
		assertThat(fieldNames(partial)).containsExactly("name", "price", "unitLabel", "keyFeatures", "description");

		assertThat(countRevisions(draftId)).isZero();
	}

	@Test
	@DisplayName("본문 없이 수정본을 저장하면 모든 필수 항목이 빠진 것으로 안내한다")
	void revisionWithoutBody() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		MvcResult result = this.mvc
			.perform(as(post(DRAFTS + "/" + draftId + "/revisions"), f.companyId(), AccountRole.COMPANY))
			.andReturn();

		assertError(result, 400, ErrorCode.REQUIRED_FIELD_MISSING);
		assertThat(fieldNames(result)).hasSize(8);
	}

	@Test
	@DisplayName("테스트 가격 99원은 400 INVALID_TEST_PRICE, 100원은 저장된다")
	void testPriceBoundary() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		Map<String, Object> body = validRevision(f);
		body.put("price", 99);
		assertError(saveRevision(f.companyId(), draftId, body).andReturn(), 400, ErrorCode.INVALID_TEST_PRICE);
		assertThat(countRevisions(draftId)).isZero();

		body.put("price", 100);
		saveRevision(f.companyId(), draftId, body).andExpect(status().isCreated());
	}

	@Test
	@DisplayName("필수값 누락이 가격·키워드 오류보다 먼저 나간다")
	void missingFieldsComeFirst() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		Map<String, Object> body = validRevision(f);
		body.put("price", 10);
		body.put("keywords", keywords(11));
		body.remove("name");

		MvcResult result = saveRevision(f.companyId(), draftId, body).andReturn();
		assertError(result, 400, ErrorCode.REQUIRED_FIELD_MISSING);
		assertThat(fieldNames(result)).containsExactly("name");
	}

	@Test
	@DisplayName("키워드 10개는 저장되고 11개는 400 TOO_MANY_KEYWORDS다")
	void keywordCountBoundary() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		Map<String, Object> body = validRevision(f);
		body.put("keywords", keywords(11));
		assertError(saveRevision(f.companyId(), draftId, body).andReturn(), 400, ErrorCode.TOO_MANY_KEYWORDS);
		assertThat(countRevisions(draftId)).isZero();

		body.put("keywords", keywords(10));
		saveRevision(f.companyId(), draftId, body).andExpect(status().isCreated());
		assertThat(storedKeywords(draftId, 1)).hasSize(10);
	}

	@Test
	@DisplayName("ROC-196: 키워드 목록에 숫자가 섞이면(\"a\", 1) 지금 동작(Jackson이 숫자를 문자열로 바꿔 받음)을 기록한다. 설명 초안 접수와 같아야 한다")
	void keywordsWithNumber() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		Map<String, Object> body = validRevision(f);
		body.put("keywords", List.of("a", 1));
		saveRevision(f.companyId(), draftId, body).andExpect(status().isCreated());
		assertThat(storedKeywords(draftId, 1)).containsExactly("a", "1");
	}

	@Test
	@DisplayName("키워드는 앞뒤 공백을 빼고 빈 값을 버린 뒤 저장하고, 개수는 정리한 뒤로 센다")
	void keywordsAreTrimmed() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		List<String> raw = new ArrayList<>(keywords(10));
		raw.set(0, "  불맛 ");
		raw.add("");
		raw.add("   ");
		raw.add(null);
		Map<String, Object> body = validRevision(f);
		body.put("keywords", raw);

		saveRevision(f.companyId(), draftId, body).andExpect(status().isCreated());
		List<String> stored = storedKeywords(draftId, 1);
		assertThat(stored).hasSize(10).startsWith("불맛");
	}

	@Test
	@DisplayName("키워드를 보내지 않으면 빈 목록으로 저장한다")
	void keywordsDefaultToEmpty() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		Map<String, Object> body = validRevision(f);
		body.remove("keywords");
		saveRevision(f.companyId(), draftId, body).andExpect(status().isCreated());

		assertThat(storedKeywords(draftId, 1)).isEmpty();
	}

	@Test
	@DisplayName("없는 카테고리·세부 카테고리가 아닌 카테고리는 400 INVALID_INPUT이고 details.fields에 categoryId가 있다")
	void categoryMustBeExistingLeaf() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		for (int categoryId : new int[] { Integer.MAX_VALUE, f.middleCategoryId(), f.topCategoryId() }) {
			Map<String, Object> body = validRevision(f);
			body.put("categoryId", categoryId);
			MvcResult result = saveRevision(f.companyId(), draftId, body).andReturn();
			assertError(result, 400, ErrorCode.INVALID_INPUT);
			assertThat(fieldNames(result)).containsExactly("categoryId");
		}
		assertThat(countRevisions(draftId)).isZero();
	}

	@Test
	@DisplayName("없는 이미지·다른 기업 이미지·운영 제작 이미지·형식이 틀린 ID는 모두 같은 400 INVALID_INPUT(mainProductImageId)이다")
	void imageMustBelongToCompany() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());
		UUID otherCompanyImage = insertImage(insertCompany());
		UUID operatorImage = insertImage(null);

		List<Object> reasons = new ArrayList<>();
		for (String imageId : new String[] { UUID.randomUUID().toString(), otherCompanyImage.toString(),
				operatorImage.toString(), "not-a-uuid" }) {
			Map<String, Object> body = validRevision(f);
			body.put("mainProductImageId", imageId);
			MvcResult result = saveRevision(f.companyId(), draftId, body).andReturn();
			assertError(result, 400, ErrorCode.INVALID_INPUT);
			assertThat(fieldNames(result)).containsExactly("mainProductImageId");
			assertThat(body(result)).doesNotContain(imageId);
			reasons.add(JsonPath.read(body(result), "$.error.details"));
		}
		// 다른 기업 이미지가 있는지 응답으로 알 수 없다.
		assertThat(reasons).allSatisfy((details) -> assertThat(details).isEqualTo(reasons.get(0)));
		assertThat(countRevisions(draftId)).isZero();
	}

	@Test
	@DisplayName("카테고리와 이미지가 모두 틀리면 두 항목을 함께 details.fields로 준다")
	void categoryAndImageErrorsTogether() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		Map<String, Object> body = validRevision(f);
		body.put("categoryId", f.middleCategoryId());
		body.put("mainProductImageId", UUID.randomUUID().toString());
		MvcResult result = saveRevision(f.companyId(), draftId, body).andReturn();

		assertError(result, 400, ErrorCode.INVALID_INPUT);
		assertThat(fieldNames(result)).containsExactly("categoryId", "mainProductImageId");
	}

	@ParameterizedTest(name = "price={0}")
	@ValueSource(strings = { "100.9", "100.0", "1e2", "1E3", "\"100\"", "\"\"", "true", "[100]", "{\"v\":100}",
			"3000000000" })
	@DisplayName("테스트 가격이 정수가 아니면(소수·지수 표기·문자열 등) 잘라 저장하지 않고 400 INVALID_INPUT(price)이다")
	void priceMustBeInteger(String rawPrice) throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		MvcResult result = saveRevisionRaw(f.companyId(), draftId, rawRevision(f, "price", rawPrice)).andReturn();

		assertError(result, 400, ErrorCode.INVALID_INPUT);
		assertThat(fieldNames(result)).containsExactly("price");
		assertThat(countRevisions(draftId)).isZero();
	}

	@ParameterizedTest(name = "categoryId={0}")
	@ValueSource(strings = { "LEAF.0", "LEAF.5", "1e1", "\"LEAF\"", "false" })
	@DisplayName("카테고리 ID가 정수가 아니면(소수·지수 표기·문자열 등) 400 INVALID_INPUT(categoryId)이다")
	void categoryIdMustBeInteger(String rawCategoryId) throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());
		String raw = rawCategoryId.replace("LEAF", String.valueOf(f.leafCategoryId()));

		MvcResult result = saveRevisionRaw(f.companyId(), draftId, rawRevision(f, "categoryId", raw)).andReturn();

		assertError(result, 400, ErrorCode.INVALID_INPUT);
		assertThat(fieldNames(result)).containsExactly("categoryId");
		assertThat(countRevisions(draftId)).isZero();
	}

	@Test
	@DisplayName("가격·카테고리가 둘 다 정수가 아니면 두 항목을 함께 주고, JSON null은 형식 오류가 아니라 누락이다")
	void nonIntegerPriceAndCategoryTogether() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		String both = rawRevision(f, "price", "99.5").replace(
				"\"categoryId\":" + f.leafCategoryId(), "\"categoryId\":\"" + f.leafCategoryId() + "\"");
		MvcResult result = saveRevisionRaw(f.companyId(), draftId, both).andReturn();
		assertError(result, 400, ErrorCode.INVALID_INPUT);
		assertThat(fieldNames(result)).containsExactly("categoryId", "price");

		MvcResult nulls = saveRevisionRaw(f.companyId(), draftId,
				rawRevision(f, "price", "null").replace("\"categoryId\":" + f.leafCategoryId(), "\"categoryId\":null"))
			.andReturn();
		assertError(nulls, 400, ErrorCode.REQUIRED_FIELD_MISSING);
		assertThat(fieldNames(nulls)).containsExactly("categoryId", "price");
	}

	@Test
	@DisplayName("다른 기업 등록 건에 정수가 아닌 가격을 보내도 소유 확인이 먼저라 403 FORBIDDEN_COMPANY다")
	void ownershipBeforePriceTypeCheck() throws Exception {
		Fixture a = fixture();
		UUID draftOfA = createDraft(a.companyId());
		Fixture b = fixture();

		assertError(saveRevisionRaw(b.companyId(), draftOfA, rawRevision(b, "price", "\"abc\"")).andReturn(), 403,
				ErrorCode.FORBIDDEN_COMPANY);
	}

	@Test
	@DisplayName("해석할 수 없는 본문은 소유 확인 전에 400 INVALID_INPUT(details 없음)이고 등록 건 데이터가 응답에 없다")
	void unreadableBodyIsRejectedBeforeOwnership() throws Exception {
		Fixture a = fixture();
		UUID draftOfA = createDraft(a.companyId());
		Map<String, Object> saved = validRevision(a);
		saved.put("name", "기업A-비공개-상품명");
		saveRevision(a.companyId(), draftOfA, saved).andExpect(status().isCreated());
		Fixture b = fixture();

		for (String rawBody : new String[] { "{\"name\":", rawRevision(b, "keywords", "{\"a\":1}") }) {
			MvcResult result = saveRevisionRaw(b.companyId(), draftOfA, rawBody).andReturn();
			assertError(result, 400, ErrorCode.INVALID_INPUT);
			assertThat(body(result)).contains("\"details\":{}").doesNotContain("기업A-비공개-상품명");
		}
		assertThat(countRevisions(draftOfA)).isEqualTo(1);
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "keyFeatures", "description" })
	@DisplayName("ROC-172: 핵심 특징(keyFeatures)·상품 상세 설명(description)은 필수다. 키 없음·null·빈 값·공백뿐이면 400 REQUIRED_FIELD_MISSING(그 항목만)이고 저장되지 않는다")
	void keyFeaturesAndDescriptionAreRequired(String fieldName) throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		for (Object value : new Object[] { "absent", null, "", " \t\n　" }) {
			Map<String, Object> body = validRevision(f);
			if ("absent".equals(value)) {
				body.remove(fieldName);
			}
			else {
				body.put(fieldName, value);
			}
			MvcResult result = saveRevision(f.companyId(), draftId, body).andReturn();
			assertError(result, 400, ErrorCode.REQUIRED_FIELD_MISSING);
			assertThat(fieldNames(result)).containsExactly(fieldName);
		}
		assertThat(countRevisions(draftId)).isZero();
	}

	@Test
	@DisplayName("ROC-172: keyFeatures·description은 앞뒤 공백을 빼고 저장하고 길이 상한이 없으며, 상세 latestRevision에 그대로 보인다")
	void keyFeaturesAndDescriptionAreStripped() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());
		String longDescription = "상세 설명 ".repeat(5_000).strip();
		Map<String, Object> body = validRevision(f);
		body.put("keyFeatures", "  간편 조리 / 닭가슴살 사용 / 매콤한 맛\n");
		body.put("description", "\t" + longDescription + "  ");

		saveRevision(f.companyId(), draftId, body).andExpect(status().isCreated());

		Map<String, Object> row = this.jdbc.queryForMap(
				"select \"keyFeatures\", description from \"productRevision\" where \"productDraftId\" = ?", draftId);
		assertThat(row).containsEntry("keyFeatures", "간편 조리 / 닭가슴살 사용 / 매콤한 맛")
			.containsEntry("description", longDescription);
		detail(f.companyId(), draftId).andExpect(status().isOk())
			.andExpect(jsonPath("$.latestRevision.keyFeatures").value("간편 조리 / 닭가슴살 사용 / 매콤한 맛"))
			.andExpect(jsonPath("$.latestRevision.description").value(longDescription));
	}

	@Test
	@DisplayName("ROC-172: 요청에 companyDescription을 보내도 다른 알 수 없는 필드처럼 무시하고 저장하며, 상세 latestRevision에는 companyDescription 키가 없다")
	void companyDescriptionIsIgnored() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());
		Map<String, Object> body = validRevision(f);
		body.put("companyDescription", "옛 화면이 보낸 상품 설명");
		body.put("unknownField", "무시");

		saveRevision(f.companyId(), draftId, body).andExpect(status().isCreated())
			.andExpect(jsonPath("$.companyDescription").doesNotExist());

		detail(f.companyId(), draftId).andExpect(status().isOk())
			.andExpect(jsonPath("$.latestRevision.keyFeatures").value("간편 조리 / 닭가슴살 사용 / 매콤한 맛"))
			.andExpect(jsonPath("$.latestRevision.description").value("기업이 쓴 상품 상세 설명"))
			.andExpect(jsonPath("$.latestRevision.companyDescription").doesNotExist());
		assertThat(this.jdbc.queryForList("""
				select column_name from information_schema.columns
				where table_schema = 'public' and table_name = 'productRevision'
				""", String.class)).contains("keyFeatures").doesNotContain("companyDescription");
	}

	// ===== 전체 중량 totalAmount·amountUnit (ROC-180) =====

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "absent", "null" })
	@DisplayName("ROC-180: 전체 중량(totalAmount)이 없거나 null이면 400 REQUIRED_FIELD_MISSING(totalAmount만)이고 저장되지 않는다")
	void totalAmountIsRequired(String value) throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());
		Map<String, Object> body = validRevision(f);
		if ("absent".equals(value)) {
			body.remove("totalAmount");
		}
		else {
			body.put("totalAmount", null);
		}

		MvcResult result = saveRevision(f.companyId(), draftId, body).andReturn();

		assertError(result, 400, ErrorCode.REQUIRED_FIELD_MISSING);
		assertThat(fieldNames(result)).containsExactly("totalAmount");
		assertThat(countRevisions(draftId)).isZero();
	}

	@ParameterizedTest(name = "totalAmount={0}")
	@ValueSource(strings = { "\"600\"", "\"\"", "true", "[600]", "{\"v\":600}", "0", "0.00", "-1", "-0.5", "600.001",
			"0.005", "1e-3", "100000000", "99999999.991", "1e400", "1.0000000000000000001" })
	@DisplayName("ROC-180: 전체 중량이 숫자가 아니거나 0 이하, 소수 셋째 자리 이상, 99999999.99 초과면 400 INVALID_INPUT(totalAmount)이고 저장되지 않는다")
	void totalAmountMustBePositiveWithTwoDecimals(String rawTotalAmount) throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		MvcResult result = saveRevisionRaw(f.companyId(), draftId, rawRevision(f, "totalAmount", rawTotalAmount))
			.andReturn();

		assertError(result, 400, ErrorCode.INVALID_INPUT);
		assertThat(fieldNames(result)).containsExactly("totalAmount");
		assertThat(countRevisions(draftId)).isZero();
	}

	@ParameterizedTest(name = "totalAmount={0} → {1}")
	@CsvSource({ "600, 600", "600.5, 600.5", "600.50, 600.5", "600.00, 600", "0.01, 0.01", "99999999.99, 99999999.99",
			"6e2, 600", "1.5E1, 15", "100000, 100000" })
	@DisplayName("ROC-180: 전체 중량은 소수 둘째 자리까지 저장하고, 상세 latestRevision.totalAmount는 뒤쪽 0과 지수 표기 없는 JSON 숫자다")
	void totalAmountIsStoredAndShownAsPlainNumber(String rawTotalAmount, String expectedJson) throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		saveRevisionRaw(f.companyId(), draftId, rawRevision(f, "totalAmount", rawTotalAmount))
			.andExpect(status().isCreated());

		BigDecimal stored = this.jdbc.queryForObject(
				"select \"totalAmount\" from \"productRevision\" where \"productDraftId\" = ?", BigDecimal.class, draftId);
		assertThat(stored).isEqualByComparingTo(expectedJson);
		String detail = body(detail(f.companyId(), draftId).andExpect(status().isOk()).andReturn());
		assertThat(detail).contains("\"totalAmount\":" + expectedJson + ",\"amountUnit\":\"g\"");
	}

	@Test
	@DisplayName("ROC-180: 수정본의 amountUnit은 고른 세부 카테고리의 단위(ml)를 복사하고, 요청에 온 amountUnit은 무시한다")
	void amountUnitIsCopiedFromCategory() throws Exception {
		Fixture f = fixture();
		this.jdbc.update("update category set \"amountUnit\" = 'ml' where id = ?", f.leafCategoryId());
		UUID draftId = createDraft(f.companyId());
		Map<String, Object> body = validRevision(f);
		body.put("totalAmount", 450);
		body.put("amountUnit", "g");

		saveRevision(f.companyId(), draftId, body).andExpect(status().isCreated());

		Map<String, Object> row = this.jdbc.queryForMap(
				"select \"totalAmount\", \"amountUnit\" from \"productRevision\" where \"productDraftId\" = ?", draftId);
		assertThat((BigDecimal) row.get("totalAmount")).isEqualByComparingTo("450");
		assertThat(row).containsEntry("amountUnit", "ml");
		detail(f.companyId(), draftId).andExpect(status().isOk())
			.andExpect(jsonPath("$.latestRevision.totalAmount").value(450))
			.andExpect(jsonPath("$.latestRevision.amountUnit").value("ml"));
	}

	@Test
	@DisplayName("ROC-180: 카테고리·가격·전체 중량 형식이 모두 틀리면 categoryId·price·totalAmount 순서로 함께 준다")
	void invalidCategoryPriceAndTotalAmountTogether() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		String all = rawRevision(f, "totalAmount", "0")
			.replace("\"price\":3000", "\"price\":99.5")
			.replace("\"categoryId\":" + f.leafCategoryId(), "\"categoryId\":\"" + f.leafCategoryId() + "\"");
		MvcResult result = saveRevisionRaw(f.companyId(), draftId, all).andReturn();

		assertError(result, 400, ErrorCode.INVALID_INPUT);
		assertThat(fieldNames(result)).containsExactly("categoryId", "price", "totalAmount");
	}

	@Test
	@DisplayName("ROC-180: 필수값 누락이 전체 중량 형식 오류보다 먼저이고, 전체 중량 형식 오류는 테스트 가격(INVALID_TEST_PRICE)보다 먼저다")
	void totalAmountFormatCheckOrder() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());

		Map<String, Object> missingName = validRevision(f);
		missingName.remove("name");
		missingName.put("totalAmount", -1);
		MvcResult missing = saveRevision(f.companyId(), draftId, missingName).andReturn();
		assertError(missing, 400, ErrorCode.REQUIRED_FIELD_MISSING);
		assertThat(fieldNames(missing)).containsExactly("name");

		Map<String, Object> lowPrice = validRevision(f);
		lowPrice.put("price", 99);
		lowPrice.put("totalAmount", 0);
		MvcResult invalid = saveRevision(f.companyId(), draftId, lowPrice).andReturn();
		assertError(invalid, 400, ErrorCode.INVALID_INPUT);
		assertThat(fieldNames(invalid)).containsExactly("totalAmount");
	}

	@Test
	@DisplayName("ROC-180: 다른 기업 등록 건에 형식이 틀린 전체 중량을 보내도 소유 확인이 먼저라 403 FORBIDDEN_COMPANY다")
	void ownershipBeforeTotalAmountCheck() throws Exception {
		Fixture a = fixture();
		UUID draftOfA = createDraft(a.companyId());
		Fixture b = fixture();

		assertError(saveRevisionRaw(b.companyId(), draftOfA, rawRevision(b, "totalAmount", "\"abc\"")).andReturn(),
				403, ErrorCode.FORBIDDEN_COMPANY);
	}

	@Test
	@DisplayName("같은 등록 건에 수정본을 동시에 저장해도 revisionNo가 겹치지 않는다")
	void concurrentSavesGetDistinctRevisionNos() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());
		AuthenticatedAccount account = new AuthenticatedAccount(f.companyId(), AccountRole.COMPANY);
		RevisionInput input = new RevisionInput("동시 저장", IntNode.valueOf(f.leafCategoryId()), IntNode.valueOf(1500),
				IntNode.valueOf(100), "100g", "핵심 특징", List.of(), "상세 설명", f.imageId().toString());

		int threads = 8;
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Future<Integer>> results = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				Callable<Integer> save = () -> {
					start.await();
					return this.service.saveRevision(account, draftId, input).revision().getRevisionNo();
				};
				results.add(pool.submit(save));
			}
			start.countDown();
			List<Integer> revisionNos = new ArrayList<>();
			for (Future<Integer> result : results) {
				revisionNos.add(result.get(30, TimeUnit.SECONDS));
			}
			assertThat(revisionNos).containsExactlyInAnyOrder(1, 2, 3, 4, 5, 6, 7, 8);
		}
		finally {
			pool.shutdownNow();
		}

		assertThat(countRevisions(draftId)).isEqualTo(threads);
		UUID latest = this.jdbc.queryForObject("select \"latestProductRevisionId\" from \"productDraft\" where id = ?",
				UUID.class, draftId);
		assertThat(this.jdbc.queryForObject("select \"revisionNo\" from \"productRevision\" where id = ?",
				Integer.class, latest))
			.isEqualTo(threads);
	}

	@Test
	@DisplayName("없는 등록 건에 수정본을 저장하면 404 DRAFT_NOT_FOUND다")
	void saveToUnknownDraft() throws Exception {
		Fixture f = fixture();

		assertError(saveRevision(f.companyId(), UUID.randomUUID(), validRevision(f)).andReturn(), 404,
				ErrorCode.DRAFT_NOT_FOUND);
	}

	// ===== 목록 =====

	@Test
	@DisplayName("목록은 자사 등록 건만 updatedAt 내림차순(같으면 id 내림차순)으로 주고 항목은 7개 필드다")
	void listsOwnDraftsInOrder() throws Exception {
		UUID companyId = insertCompany();
		UUID otherCompanyId = insertCompany();
		Instant base = Instant.parse("2026-10-20T00:00:00Z");
		UUID oldest = insertDraft(companyId, "draft", base);
		UUID newest = insertDraft(companyId, "pending", base.plusSeconds(60));
		UUID tieA = insertDraft(companyId, "draft", base.plusSeconds(30));
		UUID tieB = insertDraft(companyId, "draft", base.plusSeconds(30));
		insertDraft(otherCompanyId, "draft", base.plusSeconds(90));
		List<String> tie = (tieA.toString().compareTo(tieB.toString()) > 0)
				? List.of(tieA.toString(), tieB.toString()) : List.of(tieB.toString(), tieA.toString());

		MvcResult result = list(companyId, "").andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(2))
			.andExpect(jsonPath("$.nextCursor").isEmpty())
			.andExpect(jsonPath("$.items[0].length()").value(7))
			.andExpect(jsonPath("$.items[0].updatedAt").value(org.hamcrest.Matchers.matchesPattern(ISO_UTC)))
			.andReturn();

		assertThat(itemIds(result)).containsExactly(newest.toString(), tie.get(0), tie.get(1), oldest.toString());
	}

	@Test
	@DisplayName("목록 항목의 name·price는 최신 수정본 값이고, 수정본이 없으면 null이다")
	void listItemUsesLatestRevision() throws Exception {
		Fixture f = fixture();
		UUID withRevision = createDraft(f.companyId());
		Map<String, Object> first = validRevision(f);
		first.put("name", "첫 이름");
		saveRevision(f.companyId(), withRevision, first).andExpect(status().isCreated());
		Map<String, Object> second = validRevision(f);
		second.put("name", "마라 떡볶이");
		second.put("price", 4567);
		saveRevision(f.companyId(), withRevision, second).andExpect(status().isCreated());
		UUID withoutRevision = createDraft(f.companyId());

		list(f.companyId(), "").andExpect(status().isOk())
			.andExpect(jsonPath("$.items.length()").value(2))
			.andExpect(jsonPath("$.items[0].id").value(withoutRevision.toString()))
			.andExpect(jsonPath("$.items[0].entryPath").value("direct"))
			.andExpect(jsonPath("$.items[0].status").value("draft"))
			.andExpect(jsonPath("$.items[0].name").isEmpty())
			.andExpect(jsonPath("$.items[0].price").isEmpty())
			.andExpect(jsonPath("$.items[0].productId").isEmpty())
			.andExpect(jsonPath("$.items[1].id").value(withRevision.toString()))
			.andExpect(jsonPath("$.items[1].name").value("마라 떡볶이"))
			.andExpect(jsonPath("$.items[1].price").value(4567));
	}

	@Test
	@DisplayName("size를 생략하면 20개씩, cursor로 다음 페이지를 받고 마지막 페이지의 nextCursor는 null이다")
	void paginatesWithCursor() throws Exception {
		UUID companyId = insertCompany();
		Instant base = Instant.parse("2026-10-01T00:00:00Z");
		List<String> expected = new ArrayList<>();
		for (int i = 0; i < 25; i++) {
			expected.add(0, insertDraft(companyId, "draft", base.plusSeconds(i)).toString());
		}

		MvcResult first = list(companyId, "").andExpect(status().isOk()).andReturn();
		assertThat(itemIds(first)).containsExactlyElementsOf(expected.subList(0, 20));
		String cursor = JsonPath.read(body(first), "$.nextCursor");
		assertThat(cursor).isNotBlank().doesNotContain("=").doesNotContain("+").doesNotContain("/");

		MvcResult second = list(companyId, "cursor=" + cursor).andExpect(status().isOk()).andReturn();
		assertThat(itemIds(second)).containsExactlyElementsOf(expected.subList(20, 25));
		assertThat((Object) JsonPath.read(body(second), "$.nextCursor")).isNull();
	}

	@Test
	@DisplayName("size로 페이지 크기를 정하고 정확히 나눠떨어지는 마지막 페이지도 nextCursor가 null이다")
	void customPageSize() throws Exception {
		UUID companyId = insertCompany();
		Instant base = Instant.parse("2026-10-02T00:00:00Z");
		for (int i = 0; i < 4; i++) {
			insertDraft(companyId, "draft", base.plusSeconds(i));
		}

		MvcResult first = list(companyId, "size=2").andExpect(jsonPath("$.items.length()").value(2)).andReturn();
		String cursor = JsonPath.read(body(first), "$.nextCursor");
		assertThat(cursor).isNotNull();
		list(companyId, "size=2&cursor=" + cursor).andExpect(jsonPath("$.items.length()").value(2))
			.andExpect(jsonPath("$.nextCursor").isEmpty());
		list(companyId, "size=100").andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(4));
		list(companyId, "size=1").andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1));
	}

	@ParameterizedTest(name = "size={0}")
	@ValueSource(strings = { "0", "101", "-1", "abc", "1.5" })
	@DisplayName("size가 1~100 정수가 아니면 400 INVALID_INPUT(details.fields size)다")
	void invalidSize(String size) throws Exception {
		UUID companyId = insertCompany();

		MvcResult result = list(companyId, "size=" + size).andReturn();
		assertError(result, 400, ErrorCode.INVALID_INPUT);
		assertThat(fieldNames(result)).containsExactly("size");
	}

	@ParameterizedTest(name = "cursor={0}")
	@ValueSource(strings = { "not-base64!", "e30", "eyJ1cGRhdGVkQXQiOiJ4IiwiaWQiOiJ5In0", "W10" })
	@DisplayName("해석할 수 없는 cursor는 400 INVALID_INPUT(details.fields cursor)다")
	void invalidCursor(String cursor) throws Exception {
		UUID companyId = insertCompany();

		MvcResult result = list(companyId, "cursor=" + cursor).andReturn();
		assertError(result, 400, ErrorCode.INVALID_INPUT);
		assertThat(fieldNames(result)).containsExactly("cursor");
	}

	@Test
	@DisplayName("status로 거르고, 허용되지 않은 status는 400 INVALID_INPUT이다. 여러 값이 틀리면 모두 fields에 있다")
	void filtersByStatus() throws Exception {
		UUID companyId = insertCompany();
		Instant base = Instant.parse("2026-10-03T00:00:00Z");
		UUID pending = insertDraft(companyId, "pending", base);
		UUID rejected = insertDraft(companyId, "rejected", base.plusSeconds(1));
		insertDraft(companyId, "draft", base.plusSeconds(2));

		assertThat(itemIds(list(companyId, "status=pending").andExpect(status().isOk()).andReturn()))
			.containsExactly(pending.toString());
		assertThat(itemIds(list(companyId, "status=rejected").andReturn())).containsExactly(rejected.toString());
		assertThat(itemIds(list(companyId, "status=approved").andReturn())).isEmpty();
		assertThat(itemIds(list(companyId, "").andReturn())).hasSize(3);

		MvcResult invalid = list(companyId, "status=listed").andReturn();
		assertError(invalid, 400, ErrorCode.INVALID_INPUT);
		assertThat(fieldNames(invalid)).containsExactly("status");

		MvcResult several = list(companyId, "status=PENDING&size=0&cursor=x").andReturn();
		assertError(several, 400, ErrorCode.INVALID_INPUT);
		assertThat(fieldNames(several)).containsExactlyInAnyOrder("cursor", "size", "status");
	}

	@Test
	@DisplayName("다른 기업의 cursor를 넣어도 자사 등록 건만 나온다")
	void cursorDoesNotCrossCompanies() throws Exception {
		UUID companyA = insertCompany();
		UUID companyB = insertCompany();
		Instant base = Instant.parse("2026-10-04T00:00:00Z");
		for (int i = 0; i < 3; i++) {
			insertDraft(companyB, "draft", base.plusSeconds(i));
		}
		UUID ownA = insertDraft(companyA, "draft", base.minusSeconds(10));
		String cursorOfB = JsonPath.read(body(list(companyB, "size=1").andReturn()), "$.nextCursor");

		assertThat(itemIds(list(companyA, "cursor=" + cursorOfB).andReturn())).containsExactly(ownA.toString());
	}

	@Test
	@DisplayName("updatedAt이 같은 등록 건 3건을 size=1로 끝까지 넘기면 id 내림차순으로 빠짐·반복 없이 나온다")
	void pagesThroughTiedUpdatedAt() throws Exception {
		UUID companyId = insertCompany();
		Instant same = Instant.parse("2026-10-05T00:00:00.123456Z");
		List<String> ids = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			ids.add(insertDraft(companyId, "draft", same).toString());
		}
		ids.sort(java.util.Comparator.reverseOrder());

		assertThat(walkPages(companyId, 1)).containsExactlyElementsOf(ids);
	}

	@Test
	@DisplayName("API로 만든 등록 건(DB 시계 마이크로초)을 size=1로 끝까지 넘기면 만든 역순으로 빠짐·반복 없이 나온다")
	void pagesThroughApiCreatedDrafts() throws Exception {
		Fixture f = fixture();
		List<String> created = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			created.add(0, createDraft(f.companyId()).toString());
		}
		// 수정본을 저장하면 updatedAt이 바뀌어 맨 앞으로 온다.
		saveRevision(f.companyId(), UUID.fromString(created.get(4)), validRevision(f)).andExpect(status().isCreated());
		List<String> expected = new ArrayList<>(created.subList(0, 4));
		expected.add(0, created.get(4));

		assertThat(walkPages(f.companyId(), 1)).containsExactlyElementsOf(expected);
		assertThat(walkPages(f.companyId(), 2)).containsExactlyElementsOf(expected);
	}

	@ParameterizedTest(name = "updatedAt={0}")
	@ValueSource(strings = { "+10000-01-01T00:00:00Z", "+294277-01-01T00:00:00Z", "0000-12-31T23:59:59Z",
			"-0001-01-01T00:00:00Z", "-4714-11-24T00:00:00Z", "2026-10-01T00:00:00.123456789Z" })
	@DisplayName("커서 시각이 연도 1~9999 밖이거나 마이크로초보다 정밀하면 500이 아니라 400 INVALID_INPUT(cursor)이다")
	void cursorTimeOutOfRange(String updatedAt) throws Exception {
		UUID companyId = insertCompany();
		insertDraft(companyId, "draft", Instant.parse("2026-10-06T00:00:00Z"));

		MvcResult result = list(companyId, "cursor=" + craftCursor(updatedAt, UUID.randomUUID())).andReturn();

		assertError(result, 400, ErrorCode.INVALID_INPUT);
		assertThat(fieldNames(result)).containsExactly("cursor");
	}

	@Test
	@DisplayName("커서 시각 범위의 양 끝(0001년·9999년)은 받아들인다")
	void cursorTimeBoundaries() throws Exception {
		UUID companyId = insertCompany();
		UUID draftId = insertDraft(companyId, "draft", Instant.parse("2026-10-06T00:00:00Z"));
		UUID maxId = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");

		assertThat(itemIds(list(companyId, "cursor=" + craftCursor("9999-12-31T23:59:59.999999Z", maxId))
			.andExpect(status().isOk())
			.andReturn())).containsExactly(draftId.toString());
		assertThat(itemIds(list(companyId, "cursor=" + craftCursor("0001-01-01T00:00:00Z", maxId))
			.andExpect(status().isOk())
			.andReturn())).isEmpty();
	}

	// ===== 상세 =====

	@Test
	@DisplayName("상세는 최신 수정본·최신 문구 검사·심사 기록(최근 것부터)을 명세 모양으로 준다")
	void detailShowsLatestRevisionAndReviews() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());
		Map<String, Object> first = validRevision(f);
		first.put("name", "첫 수정본");
		MvcResult saved1 = saveRevision(f.companyId(), draftId, first).andReturn();
		UUID revision1 = UUID.fromString(JsonPath.read(body(saved1), "$.id"));
		Map<String, Object> second = validRevision(f);
		second.put("name", "마라 떡볶이");
		second.put("price", 4500);
		second.put("unitLabel", "130g×4");
		second.put("keywords", List.of("불맛", "마라"));
		second.put("description", "소개문");
		MvcResult saved2 = saveRevision(f.companyId(), draftId, second).andReturn();
		UUID revision2 = UUID.fromString(JsonPath.read(body(saved2), "$.id"));

		Instant submitted = Instant.parse("2026-10-21T01:00:00Z");
		UUID olderReview = insertReview(draftId, revision1, "rejected", "브랜드명이 들어 있습니다.", submitted);
		UUID newerReview = insertReview(draftId, revision2, "rejected", "가격 표기를 확인해 주세요.",
				submitted.plus(1, ChronoUnit.HOURS));
		this.jdbc.update("update \"productDraft\" set status = 'rejected' where id = ?", draftId);
		// 저장 API가 남긴 검사 행(지금 시각)을 지우고 정해 둔 시각의 검사로 최신 검사 고르기를 확인한다.
		this.jdbc.update("delete from \"productCheck\" where \"productRevisionId\" in (?, ?)", revision1, revision2);
		insertCheck(revision1, "fail", Instant.parse("2026-10-21T00:00:00Z"));
		insertCheck(revision2, "fail", Instant.parse("2026-10-21T00:00:00Z"));
		insertCheck(revision2, "pass", Instant.parse("2026-10-21T00:30:00Z"));

		detail(f.companyId(), draftId).andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(8))
			.andExpect(jsonPath("$.id").value(draftId.toString()))
			.andExpect(jsonPath("$.entryPath").value("direct"))
			.andExpect(jsonPath("$.status").value("rejected"))
			.andExpect(jsonPath("$.productId").isEmpty())
			.andExpect(jsonPath("$.updatedAt").value(org.hamcrest.Matchers.matchesPattern(ISO_UTC)))
			.andExpect(jsonPath("$.latestRevision.length()").value(13))
			.andExpect(jsonPath("$.latestRevision.id").value(revision2.toString()))
			.andExpect(jsonPath("$.latestRevision.revisionNo").value(2))
			.andExpect(jsonPath("$.latestRevision.name").value("마라 떡볶이"))
			.andExpect(jsonPath("$.latestRevision.categoryId").value(f.leafCategoryId()))
			.andExpect(jsonPath("$.latestRevision.price").value(4500))
			.andExpect(jsonPath("$.latestRevision.totalAmount").value(600))
			.andExpect(jsonPath("$.latestRevision.amountUnit").value("g"))
			.andExpect(jsonPath("$.latestRevision.unitLabel").value("130g×4"))
			.andExpect(jsonPath("$.latestRevision.keyFeatures").value("간편 조리 / 닭가슴살 사용 / 매콤한 맛"))
			.andExpect(jsonPath("$.latestRevision.companyDescription").doesNotExist())
			.andExpect(jsonPath("$.latestRevision.keywords[0]").value("불맛"))
			.andExpect(jsonPath("$.latestRevision.keywords[1]").value("마라"))
			.andExpect(jsonPath("$.latestRevision.description").value("소개문"))
			.andExpect(jsonPath("$.latestRevision.mainProductImageId").value(f.imageId().toString()))
			.andExpect(jsonPath("$.latestRevision.createdAt").value(org.hamcrest.Matchers.matchesPattern(ISO_UTC)))
			.andExpect(jsonPath("$.latestProductCheck.length()").value(3))
			.andExpect(jsonPath("$.latestProductCheck.result").value("pass"))
			.andExpect(jsonPath("$.latestProductCheck.hits[0].text").value("예시"))
			.andExpect(jsonPath("$.latestProductCheck.checkedAt").value("2026-10-21T00:30:00Z"))
			.andExpect(jsonPath("$.reviews.length()").value(2))
			.andExpect(jsonPath("$.reviews[0].length()").value(5))
			.andExpect(jsonPath("$.reviews[0].id").value(newerReview.toString()))
			.andExpect(jsonPath("$.reviews[0].status").value("rejected"))
			.andExpect(jsonPath("$.reviews[0].reason").value("가격 표기를 확인해 주세요."))
			.andExpect(jsonPath("$.reviews[0].submittedAt").value("2026-10-21T02:00:00Z"))
			.andExpect(jsonPath("$.reviews[0].reviewedAt").value(org.hamcrest.Matchers.matchesPattern(ISO_UTC)))
			.andExpect(jsonPath("$.reviews[1].id").value(olderReview.toString()));
	}

	@Test
	@DisplayName("수정본이 아직 없으면 latestRevision·latestProductCheck는 null, reviews는 빈 목록이다")
	void detailWithoutRevision() throws Exception {
		UUID companyId = insertCompany();
		UUID draftId = createDraft(companyId);

		detail(companyId, draftId).andExpect(status().isOk())
			.andExpect(jsonPath("$.latestRevision").isEmpty())
			.andExpect(jsonPath("$.latestProductCheck").isEmpty())
			.andExpect(jsonPath("$.reviews").isArray())
			.andExpect(jsonPath("$.reviews.length()").value(0));
	}

	@Test
	@DisplayName("문구 검사 결과가 없으면(ROC-129 이전에 저장된 수정본) latestProductCheck는 null이다")
	void detailWithoutCheck() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());
		saveRevision(f.companyId(), draftId, validRevision(f)).andExpect(status().isCreated());
		// 검사 행이 없는 옛 수정본을 흉내 낸다.
		this.jdbc.update("""
				delete from "productCheck" where "productRevisionId" in
				  (select id from "productRevision" where "productDraftId" = ?)
				""", draftId);

		detail(f.companyId(), draftId).andExpect(status().isOk())
			.andExpect(jsonPath("$.latestRevision.revisionNo").value(1))
			.andExpect(jsonPath("$.latestProductCheck").isEmpty());
	}

	@Test
	@DisplayName("없는 등록 건 상세는 404 DRAFT_NOT_FOUND다")
	void detailOfUnknownDraft() throws Exception {
		assertError(detail(insertCompany(), UUID.randomUUID()).andReturn(), 404, ErrorCode.DRAFT_NOT_FOUND);
	}

	// ===== 다른 기업·역할 (ROC-110 규칙) =====

	@Test
	@DisplayName("기업 B가 A의 등록 건 상세를 요청하면 403 FORBIDDEN_COMPANY이고 A의 상품명·가격·수정본이 응답에 없다")
	void otherCompanyCannotReadDetail() throws Exception {
		Fixture a = fixture();
		UUID draftOfA = createDraft(a.companyId());
		Map<String, Object> body = validRevision(a);
		body.put("name", "기업A-비공개-상품명");
		body.put("price", 98765);
		String revisionId = JsonPath.read(body(saveRevision(a.companyId(), draftOfA, body).andReturn()), "$.id");
		UUID companyB = insertCompany();

		MvcResult result = detail(companyB, draftOfA).andReturn();

		assertError(result, 403, ErrorCode.FORBIDDEN_COMPANY);
		assertThat(body(result)).doesNotContain("기업A-비공개-상품명")
			.doesNotContain("98765")
			.doesNotContain(revisionId)
			.doesNotContain(a.companyId().toString())
			.doesNotContain("기업이 쓴 상품 설명");
	}

	@Test
	@DisplayName("기업 B가 A의 등록 건에 수정본을 저장하면 403 FORBIDDEN_COMPANY이고 수정본이 생기지 않는다")
	void otherCompanyCannotSaveRevision() throws Exception {
		Fixture a = fixture();
		UUID draftOfA = createDraft(a.companyId());
		Map<String, Object> body = validRevision(a);
		body.put("name", "기업A-비공개-상품명");
		saveRevision(a.companyId(), draftOfA, body).andExpect(status().isCreated());
		Fixture b = fixture();

		// 유효한 본문이든 빈 본문이든 소유 확인이 먼저다.
		for (Map<String, Object> attempt : List.of(validRevision(b), new HashMap<String, Object>())) {
			MvcResult result = saveRevision(b.companyId(), draftOfA, attempt).andReturn();
			assertError(result, 403, ErrorCode.FORBIDDEN_COMPANY);
			assertThat(body(result)).doesNotContain("기업A-비공개-상품명");
		}
		assertThat(countRevisions(draftOfA)).isEqualTo(1);
		assertThat(this.jdbc.queryForObject("select name from \"productRevision\" where \"productDraftId\" = ?",
				String.class, draftOfA))
			.isEqualTo("기업A-비공개-상품명");
	}

	@Test
	@DisplayName("A의 목록에 B의 등록 건이 없다")
	void listExcludesOtherCompany() throws Exception {
		UUID companyA = insertCompany();
		UUID companyB = insertCompany();
		UUID draftOfA = createDraft(companyA);
		UUID draftOfB = createDraft(companyB);

		MvcResult result = list(companyA, "").andExpect(status().isOk()).andReturn();
		assertThat(itemIds(result)).containsExactly(draftOfA.toString());
		assertThat(body(result)).doesNotContain(draftOfB.toString());
	}

	@Test
	@DisplayName("소비자·운영자 토큰은 403 FORBIDDEN, 토큰이 없으면 401 UNAUTHORIZED다")
	void onlyCompaniesCanCall() throws Exception {
		Fixture f = fixture();
		UUID draftId = createDraft(f.companyId());
		String revisionBody = JSON.writeValueAsString(validRevision(f));

		List<MockHttpServletRequestBuilder> requests = List.of(
				post(DRAFTS).contentType(MediaType.APPLICATION_JSON).content("{\"entryPath\":\"direct\"}"),
				get(DRAFTS), get(DRAFTS + "/" + draftId),
				post(DRAFTS + "/" + draftId + "/revisions").contentType(MediaType.APPLICATION_JSON)
					.content(revisionBody));
		for (MockHttpServletRequestBuilder request : requests) {
			assertError(this.mvc.perform(request).andReturn(), 401, ErrorCode.UNAUTHORIZED);
			for (AccountRole role : new AccountRole[] { AccountRole.CONSUMER, AccountRole.OPERATOR }) {
				assertError(this.mvc.perform(as(request, UUID.randomUUID(), role)).andReturn(), 403,
						ErrorCode.FORBIDDEN);
			}
		}
		assertThat(countRevisions(draftId)).isZero();
	}

	// ===== 도우미 =====

	private Fixture fixture() {
		UUID companyId = insertCompany();
		int top = insertCategory(1, null);
		int middle = insertCategory(2, top);
		int leaf = insertCategory(3, middle);
		return new Fixture(companyId, top, middle, leaf, insertImage(companyId));
	}

	private Map<String, Object> validRevision(Fixture f) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("name", "테스트 그래놀라바");
		body.put("categoryId", f.leafCategoryId());
		body.put("price", 3000);
		body.put("totalAmount", 600);
		body.put("unitLabel", "120g");
		body.put("keyFeatures", "간편 조리 / 닭가슴살 사용 / 매콤한 맛");
		body.put("keywords", List.of("그래놀라", "간식"));
		body.put("description", "기업이 쓴 상품 상세 설명");
		body.put("mainProductImageId", f.imageId().toString());
		return body;
	}

	private UUID insertCompany() {
		String loginId = "co_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		String bizRegNo = String.valueOf(ThreadLocalRandom.current().nextLong(1_000_000_000L, 10_000_000_000L));
		return this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash") values ('가온식품', ?, ?, 'unused')
				returning id
				""", UUID.class, bizRegNo, loginId);
	}

	private int insertCategory(int depth, Integer parentId) {
		return this.jdbc.queryForObject("""
				insert into category (depth, "parentCategoryId", name, "naverCategoryCode") values (?, ?, ?, 'T-' || gen_random_uuid()) returning id
				""", Integer.class, depth, parentId, "카테고리-" + UUID.randomUUID());
	}

	private UUID insertImage(UUID companyId) {
		return this.jdbc.queryForObject("""
				insert into "productImage" ("companyId", "imageType", "storageKey", "mimeType", "byteSize")
				values (?, ?, ?, 'image/png', 1024) returning id
				""", UUID.class, companyId, (companyId != null) ? "upload" : "internal",
				"images/" + UUID.randomUUID() + ".png");
	}

	private UUID insertDraft(UUID companyId, String status, Instant updatedAt) {
		return this.jdbc.queryForObject("""
				insert into "productDraft" ("companyId", "entryPath", status, "updatedAt") values (?, 'direct', ?, ?)
				returning id
				""", UUID.class, companyId, status, Timestamp.from(updatedAt));
	}

	private UUID insertReview(UUID draftId, UUID revisionId, String status, String reason, Instant submittedAt) {
		return this.jdbc.queryForObject("""
				insert into "productReview" ("productDraftId", "productRevisionId", "submittedAt", status, reason, "reviewedAt")
				values (?, ?, ?, ?, ?, ?) returning id
				""", UUID.class, draftId, revisionId, Timestamp.from(submittedAt), status, reason,
				Timestamp.from(submittedAt.plusSeconds(600)));
	}

	private void insertCheck(UUID revisionId, String result, Instant checkedAt) {
		this.jdbc.update("""
				insert into "productCheck" ("productRevisionId", result, hits, "checkedAt")
				values (?, ?, '[{"text":"예시","start":0,"end":2}]'::jsonb, ?)
				""", revisionId, result, Timestamp.from(checkedAt));
	}

	private UUID createDraft(UUID companyId) throws Exception {
		MvcResult result = this.mvc
			.perform(as(post(DRAFTS), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content("{\"entryPath\":\"direct\"}"))
			.andExpect(status().isCreated())
			.andReturn();
		return UUID.fromString(JsonPath.read(body(result), "$.id"));
	}

	private org.springframework.test.web.servlet.ResultActions saveRevision(UUID companyId, UUID draftId,
			Map<String, Object> body) throws Exception {
		return this.mvc.perform(as(post(DRAFTS + "/" + draftId + "/revisions"), companyId, AccountRole.COMPANY)
			.contentType(MediaType.APPLICATION_JSON)
			.content(JSON.writeValueAsString(body)));
	}

	/**
	 * 정상 본문에서 한 필드만 JSON 원문(raw) 그대로 바꾼다. Map으로 만들면 100.9·1e2 같은 표기가 유지되지 않아 문자열로 바꾼다.
	 */
	private String rawRevision(Fixture f, String fieldName, String rawValue) {
		Map<String, Object> body = validRevision(f);
		body.put(fieldName, "__RAW__");
		return JSON.writeValueAsString(body).replace("\"__RAW__\"", rawValue);
	}

	private org.springframework.test.web.servlet.ResultActions saveRevisionRaw(UUID companyId, UUID draftId,
			String rawBody) throws Exception {
		return this.mvc.perform(as(post(DRAFTS + "/" + draftId + "/revisions"), companyId, AccountRole.COMPANY)
			.contentType(MediaType.APPLICATION_JSON)
			.content(rawBody));
	}

	/**
	 * 첫 페이지부터 nextCursor가 null이 될 때까지 넘기며 id를 모은다. 반복이 생겨 끝나지 않는 경우를 막으려고 횟수를 제한한다.
	 */
	private List<String> walkPages(UUID companyId, int size) throws Exception {
		List<String> ids = new ArrayList<>();
		String cursor = null;
		for (int page = 0; page < 50; page++) {
			String query = "size=" + size + ((cursor != null) ? "&cursor=" + cursor : "");
			MvcResult result = list(companyId, query).andExpect(status().isOk()).andReturn();
			List<String> pageIds = itemIds(result);
			assertThat(pageIds.size()).isLessThanOrEqualTo(size);
			ids.addAll(pageIds);
			cursor = JsonPath.read(body(result), "$.nextCursor");
			if (cursor == null) {
				return ids;
			}
		}
		throw new AssertionError("50페이지를 넘겨도 끝나지 않았다: " + ids);
	}

	private static String craftCursor(String updatedAt, UUID id) {
		String json = "{\"updatedAt\":\"" + updatedAt + "\",\"id\":\"" + id + "\"}";
		return java.util.Base64.getUrlEncoder()
			.withoutPadding()
			.encodeToString(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
	}

	private org.springframework.test.web.servlet.ResultActions list(UUID companyId, String query) throws Exception {
		return this.mvc.perform(as(get(DRAFTS + (query.isEmpty() ? "" : "?" + query)), companyId,
				AccountRole.COMPANY));
	}

	private org.springframework.test.web.servlet.ResultActions detail(UUID companyId, UUID draftId)
			throws Exception {
		return this.mvc.perform(as(get(DRAFTS + "/" + draftId), companyId, AccountRole.COMPANY));
	}

	private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, UUID accountId,
			AccountRole role) {
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.tokens.issueAccessToken(accountId, role));
	}

	private int countDrafts(UUID companyId) {
		return this.jdbc.queryForObject("select count(*) from \"productDraft\" where \"companyId\" = ?",
				Integer.class, companyId);
	}

	private int countRevisions(UUID draftId) {
		return this.jdbc.queryForObject("select count(*) from \"productRevision\" where \"productDraftId\" = ?",
				Integer.class, draftId);
	}

	private List<String> storedKeywords(UUID draftId, int revisionNo) {
		String[] keywords = this.jdbc.queryForObject("""
				select keywords from "productRevision" where "productDraftId" = ? and "revisionNo" = ?
				""", (rs, rowNum) -> (String[]) rs.getArray(1).getArray(), draftId, revisionNo);
		return Arrays.asList(keywords);
	}

	private static List<String> keywords(int count) {
		List<String> keywords = new ArrayList<>();
		for (int i = 1; i <= count; i++) {
			keywords.add("키워드" + i);
		}
		return keywords;
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString();
	}

	private static List<String> itemIds(MvcResult result) throws Exception {
		return JsonPath.read(body(result), "$.items[*].id");
	}

	private static List<String> fieldNames(MvcResult result) throws Exception {
		return JsonPath.read(body(result), "$.error.details.fields[*].field");
	}

	private static void assertError(MvcResult result, int status, ErrorCode code) throws Exception {
		assertThat(result.getResponse().getStatus()).isEqualTo(status);
		assertThat(result.getResponse().getContentType()).startsWith("application/json");
		String requestId = result.getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(requestId).startsWith("req_");
		String body = body(result);
		assertThat((String) JsonPath.read(body, "$.error.code")).isEqualTo(code.name());
		assertThat((String) JsonPath.read(body, "$.error.message")).isEqualTo(code.message());
		assertThat((String) JsonPath.read(body, "$.error.requestId")).isEqualTo(requestId);
	}

	private record Fixture(UUID companyId, int topCategoryId, int middleCategoryId, int leafCategoryId,
			UUID imageId) {
	}

}
