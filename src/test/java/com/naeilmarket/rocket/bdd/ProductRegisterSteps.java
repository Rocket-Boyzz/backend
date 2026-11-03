package com.naeilmarket.rocket.bdd;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 진열 요청·승인(features/product-register.feature)의 연결 코드. 기업 K와 등록 건 D1을 준비하고 D1의 등록 상태를 만든다.
 * TC-REG-006은 D1에 수정본을 더 저장해 최신 수정본의 내용 검사 결과를 만들고, 진열 요청 응답과 만들어진 심사 수를 확인한다.
 *
 * <p>
 * 등록 건 생성·수정본 저장·진열 요청·승인·반려는 실제 API를 부른다. 계정·카테고리·이미지 행은 가입·업로드 흐름이 이 시나리오의 대상이 아니라 DB에 직접 넣는다.
 * 다른 연결 코드(장보기 등)는 이 클래스를 주입받아 D1의 상품 ID·상품명을 읽는다.
 */
public class ProductRegisterSteps {

	private static final String DRAFTS = "/api/v1/product-drafts";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	/** 테스트 전용 금지어 목록(content-check/test-banned-terms.txt)의 "신라면"이 들어간 소개문. 내용 검사에 걸린다. */
	private static final String BANNED_DESCRIPTION = "신라면보다 맛있는 라면";

	/** 금지어 없는 상품 상세 설명. 수정본 저장에 필수다(ROC-172). */
	private static final String DEFAULT_DESCRIPTION = "산지에서 바로 보내는 사과";

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	private UUID companyId;

	private String companyToken;

	private UUID draftId;

	private String productName;

	private int categoryId;

	private UUID imageId;

	private MvcResult submitResult;

	@Given("기업 K 계정으로 로그인해 있고")
	public void companyLoggedIn() {
		String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		String bizRegNo = String.format("%010d", ThreadLocalRandom.current().nextLong(10_000_000_000L));
		this.companyId = this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash")
				values (?, ?, ?, 'not-a-real-hash') returning id""", UUID.class, "기업K-" + suffix, bizRegNo,
				"k_" + suffix);
		this.companyToken = this.tokens.issueAccessToken(this.companyId, AccountRole.COMPANY);
	}

	@Given("기업 K의 테스트 상품 등록 건 D1이 있다")
	public void draftExists() throws Exception {
		MvcResult created = this.mvc
			.perform(post(DRAFTS).header(HttpHeaders.AUTHORIZATION, bearer(this.companyToken))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"entryPath\":\"direct\"}"))
			.andReturn();
		assertThat(created.getResponse().getStatus()).as("등록 건 생성").isEqualTo(201);
		this.draftId = UUID.fromString(JsonPath.read(created.getResponse().getContentAsString(), "$.id"));

		// 상품명은 목록에서 D1의 상품을 알아보는 표시로 쓴다. 다른 시나리오 데이터와 겹치지 않게 고유하게 만든다.
		this.productName = "D1 테스트 상품 " + UUID.randomUUID();
		this.categoryId = insertLeafCategory();
		this.imageId = insertCompanyImage();
		saveRevision(null);
	}

	@Given("D1의 최신 수정본에 대한 최신 내용 검사 결과가 {word}이고")
	public void latestCheckResultIs(String result) throws Exception {
		switch (result) {
			case "pass" -> {
				// 배경에서 저장한 금지어 없는 수정본이 최신이다.
			}
			case "fail" -> saveRevision(BANNED_DESCRIPTION);
			default -> throw new IllegalArgumentException("지원하지 않는 검사 결과: " + result);
		}
		assertThat(latestCheckResult()).as("D1 최신 수정본의 최신 검사 결과").isEqualTo(result);
	}

	@Given("D1의 첫 번째 수정본은 내용 검사를 통과했고")
	public void firstRevisionPassed() {
		assertThat(checkResultOf(1)).as("첫 번째 수정본의 검사 결과").isEqualTo("pass");
	}

	@Given("D1의 두 번째 수정본 소개문에 {string}이 들어가 내용 검사에 실패했고")
	public void secondRevisionFailed(String description) throws Exception {
		saveRevision(description);
		assertThat(checkResultOf(2)).as("두 번째 수정본의 검사 결과").isEqualTo("fail");
	}

	@When("기업 K가 D1의 진열을 요청하면")
	public void companySubmits() throws Exception {
		this.submitResult = requestSubmit();
	}

	@Then("^진열 요청은 (접수됨|거부됨)(?:이)?다$")
	public void submitOutcome(String outcome) throws Exception {
		int status = this.submitResult.getResponse().getStatus();
		int reviews = this.jdbc.queryForObject("select count(*) from \"productReview\" where \"productDraftId\" = ?",
				Integer.class, this.draftId);
		if ("접수됨".equals(outcome)) {
			assertThat(status).as("진열 요청 응답").isEqualTo(201);
			assertThat(reviews).as("만들어진 심사").isEqualTo(1);
			return;
		}
		assertThat(status).as("진열 요청 응답").isEqualTo(400);
		assertThat((String) JsonPath.read(this.submitResult.getResponse().getContentAsString(), "$.error.code"))
			.isEqualTo(ErrorCode.CONTENT_CHECK_FAILED.name());
		assertThat(reviews).as("만들어진 심사").isZero();
	}

	@Given("D1의 상태가 {word}이고")
	public void draftStatusIs(String status) throws Exception {
		switch (status) {
			case "draft" -> {
				// 등록 건을 만들고 수정본만 저장한 상태다.
			}
			case "pending" -> submit();
			case "approved" -> approve(submit());
			case "rejected" -> reject(submit());
			default -> throw new IllegalArgumentException("지원하지 않는 등록 상태: " + status);
		}
		String actual = this.jdbc.queryForObject("select status from \"productDraft\" where id = ?", String.class,
				this.draftId);
		assertThat(actual).as("D1의 등록 상태").isEqualTo(status);
	}

	/** D1의 진열 상품 ID. 승인 전에는 {@code product} 행이 없어 {@code null}이다. */
	UUID d1ProductId() {
		return this.jdbc.queryForObject("select \"productId\" from \"productDraft\" where id = ?", UUID.class,
				this.draftId);
	}

	UUID d1DraftId() {
		return this.draftId;
	}

	String d1ProductName() {
		return this.productName;
	}

	/**
	 * D1에 수정본을 하나 더 저장한다. 핵심 특징(keyFeatures)·상품 상세 설명(description)은 필수라(ROC-172) 늘 보낸다.
	 * {@code description}이 {@code null}이면 금지어 없는 기본 설명을 쓴다.
	 */
	private void saveRevision(String description) throws Exception {
		Map<String, Object> revision = new LinkedHashMap<>();
		revision.put("name", this.productName);
		revision.put("categoryId", this.categoryId);
		revision.put("price", 2_900);
		revision.put("totalAmount", 500);
		revision.put("unitLabel", "500g");
		revision.put("keyFeatures", "산지 직송 / 아삭한 식감");
		revision.put("keywords", List.of("사과"));
		revision.put("description", (description != null) ? description : DEFAULT_DESCRIPTION);
		revision.put("mainProductImageId", this.imageId.toString());
		MvcResult saved = this.mvc
			.perform(post(DRAFTS + "/" + this.draftId + "/revisions")
				.header(HttpHeaders.AUTHORIZATION, bearer(this.companyToken))
				.contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(revision)))
			.andReturn();
		assertThat(saved.getResponse().getStatus()).as("수정본 저장").isEqualTo(201);
	}

	/** D1 최신 수정본의 최신 검사 결과(pass·fail). */
	private String latestCheckResult() {
		return this.jdbc.queryForObject("""
				select c.result from "productCheck" c
				join "productDraft" d on d."latestProductRevisionId" = c."productRevisionId"
				where d.id = ? order by c."checkedAt" desc, c.id desc limit 1""", String.class, this.draftId);
	}

	/** D1의 {@code revisionNo}번째 수정본의 최신 검사 결과(pass·fail). */
	private String checkResultOf(int revisionNo) {
		return this.jdbc.queryForObject("""
				select c.result from "productCheck" c
				join "productRevision" r on r.id = c."productRevisionId"
				where r."productDraftId" = ? and r."revisionNo" = ? order by c."checkedAt" desc, c.id desc limit 1""",
				String.class, this.draftId, revisionNo);
	}

	private MvcResult requestSubmit() throws Exception {
		return this.mvc
			.perform(post(DRAFTS + "/" + this.draftId + "/submit")
				.header(HttpHeaders.AUTHORIZATION, bearer(this.companyToken))
				.header(IdempotencyService.HEADER, "submit-" + UUID.randomUUID()))
			.andReturn();
	}

	private UUID submit() throws Exception {
		MvcResult submitted = requestSubmit();
		assertThat(submitted.getResponse().getStatus()).as("진열 요청").isEqualTo(201);
		return UUID.fromString(JsonPath.read(submitted.getResponse().getContentAsString(), "$.productReviewId"));
	}

	private void approve(UUID productReviewId) throws Exception {
		MvcResult approved = this.mvc
			.perform(post("/api/v1/operator/product-reviews/" + productReviewId + "/approve")
				.header(HttpHeaders.AUTHORIZATION, bearer(this.tokens.issueAccessToken(insertOperator(),
						AccountRole.OPERATOR))))
			.andReturn();
		assertThat(approved.getResponse().getStatus()).as("운영자 승인").isEqualTo(200);
	}

	private void reject(UUID productReviewId) throws Exception {
		MvcResult rejected = this.mvc
			.perform(post("/api/v1/operator/product-reviews/" + productReviewId + "/reject")
				.header(HttpHeaders.AUTHORIZATION, bearer(this.tokens.issueAccessToken(insertOperator(),
						AccountRole.OPERATOR)))
				.contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(Map.of("reason", "상표가 드러납니다."))))
			.andReturn();
		assertThat(rejected.getResponse().getStatus()).as("운영자 반려").isEqualTo(200);
	}

	/** 대분류 → 카테고리 → 세부 카테고리를 새로 넣고 세부 카테고리 ID를 돌려준다. 수정본은 세부 카테고리만 받는다. */
	private int insertLeafCategory() {
		Integer parentId = null;
		Integer id = null;
		for (int depth = 1; depth <= 3; depth++) {
			id = this.jdbc.queryForObject(
					"insert into category (\"parentCategoryId\", depth, name) values (?, ?, ?) returning id",
					Integer.class, parentId, depth, "카테고리-" + UUID.randomUUID());
			parentId = id;
		}
		return id;
	}

	private UUID insertCompanyImage() {
		return this.jdbc.queryForObject("""
				insert into "productImage" ("companyId", "imageType", "storageKey", "mimeType", "byteSize")
				values (?, 'upload', ?, 'image/png', 1) returning id""", UUID.class, this.companyId,
				"product-images/" + UUID.randomUUID() + ".png");
	}

	private UUID insertOperator() {
		return this.jdbc.queryForObject("""
				insert into operator ("loginId", "passwordHash") values (?, 'not-a-real-hash') returning id""",
				UUID.class, "op_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
	}

	private static String bearer(String token) {
		return "Bearer " + token;
	}

}
