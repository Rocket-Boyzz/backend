package com.naeilmarket.rocket.bdd;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import io.cucumber.java.en.Given;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 진열 요청·승인(features/product-register.feature)의 연결 코드. 기업 K와 등록 건 D1을 준비하고 D1의 등록 상태를 만든다.
 *
 * <p>
 * 등록 건 생성·수정본 저장·진열 요청·승인은 실제 API를 부른다. 반려 API(ROC-130)는 아직 없어 rejected만 진열 요청 뒤 DB를 직접
 * 바꾼다. 계정·카테고리·이미지 행은 가입·업로드 흐름이 이 시나리오의 대상이 아니라 DB에 직접 넣는다.
 * 다른 연결 코드(장보기 등)는 이 클래스를 주입받아 D1의 상품 ID·상품명을 읽는다.
 */
public class ProductRegisterSteps {

	private static final String DRAFTS = "/api/v1/product-drafts";

	private static final JsonMapper JSON = JsonMapper.builder().build();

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
		Map<String, Object> revision = Map.of("name", this.productName, "categoryId", insertLeafCategory(), "price",
				2_900, "unitLabel", "500g", "companyDescription", "산지에서 바로 보내는 사과", "keywords", List.of("사과"),
				"mainProductImageId", insertCompanyImage().toString());
		MvcResult saved = this.mvc
			.perform(post(DRAFTS + "/" + this.draftId + "/revisions")
				.header(HttpHeaders.AUTHORIZATION, bearer(this.companyToken))
				.contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(revision)))
			.andReturn();
		assertThat(saved.getResponse().getStatus()).as("수정본 저장").isEqualTo(201);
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

	private UUID submit() throws Exception {
		MvcResult submitted = this.mvc
			.perform(post(DRAFTS + "/" + this.draftId + "/submit")
				.header(HttpHeaders.AUTHORIZATION, bearer(this.companyToken))
				.header(IdempotencyService.HEADER, "submit-" + UUID.randomUUID()))
			.andReturn();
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

	// 반려 API(ROC-130)가 생기면 그 API로 바꾼다.
	private void reject(UUID productReviewId) {
		UUID operatorId = insertOperator();
		this.jdbc.update("""
				update "productReview" set status = 'rejected', reason = '상표가 드러납니다.', "operatorId" = ?,
				  "reviewedAt" = now()
				where id = ?""", operatorId, productReviewId);
		this.jdbc.update("update \"productDraft\" set status = 'rejected' where id = ?", this.draftId);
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
