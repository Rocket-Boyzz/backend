package com.naeilmarket.rocket.bdd;

import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import io.cucumber.java.en.Given;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 진열 요청과 운영자 승인(features/product-register.feature)의 연결 코드. 준비(기업·등록 건·심사 행, 요청)와 확인만 한다.
 * 기업 K·등록 건 D1은 시나리오마다 새로 만들어 다른 테스트 데이터와 섞이지 않게 한다.
 *
 * <p>
 * 승인 전에는 진열 상품(product) 행이 없어 D1을 가리킬 수 있는 id가 등록 건 id뿐이다. 장보기 문장({@link ShoppingSteps})은
 * 이 클래스에서 D1의 등록 건 id·진열 상품 id·상품명을 읽는다.
 */
public class ProductRegisterSteps {

	private static final int REVISION_PRICE = 3000;

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	private UUID companyId;

	/** 기업 K의 accessToken. 기업 API를 부르는 문장이 쓴다. */
	private String companyToken;

	private UUID draftId;

	private UUID revisionId;

	@Given("기업 K 계정으로 로그인해 있고")
	public void companyLoggedIn() {
		String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		String bizRegNo = String.valueOf(ThreadLocalRandom.current().nextLong(1_000_000_000L, 10_000_000_000L));
		this.companyId = this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash") values (?, ?, ?, 'unused')
				returning id
				""", UUID.class, "기업K-" + suffix, bizRegNo, "k_" + suffix);
		this.companyToken = this.tokens.issueAccessToken(this.companyId, AccountRole.COMPANY);
	}

	/**
	 * 수정본 1개(세부 카테고리·대표 이미지 포함)가 있는 draft 상태의 등록 건. 상품명은 장보기 목록에서 D1을 알아볼 수 있게
	 * 시나리오마다 다르게 만든다(다른 시나리오가 승인한 D1 상품과 섞이지 않게).
	 */
	@Given("기업 K의 테스트 상품 등록 건 D1이 있다")
	public void draftExists() {
		int top = insertCategory(1, null);
		int leaf = insertCategory(3, insertCategory(2, top));
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("companyId", "imageType", "storageKey", "mimeType", "byteSize")
				values (?, 'upload', ?, 'image/png', 1024) returning id
				""", UUID.class, this.companyId, "images/" + UUID.randomUUID() + ".png");
		this.draftId = this.jdbc.queryForObject("""
				insert into "productDraft" ("companyId", "entryPath", status) values (?, 'direct', 'draft') returning id
				""", UUID.class, this.companyId);
		this.revisionId = this.jdbc.queryForObject("""
				insert into "productRevision"
				  ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel", "companyDescription",
				   keywords, "mainProductImageId")
				values (?, 1, ?, ?, ?, '120g', '기업이 쓴 상품 설명', array['그래놀라'], ?) returning id
				""", UUID.class, this.draftId, "D1 그래놀라바 " + UUID.randomUUID(), leaf, REVISION_PRICE, imageId);
		this.jdbc.update("update \"productDraft\" set \"latestProductRevisionId\" = ? where id = ?", this.revisionId,
				this.draftId);
	}

	/**
	 * 등록 건의 상태를 맞춘다.
	 * <ul>
	 * <li>draft: 그대로(수정본만 있음)</li>
	 * <li>pending: 진열 요청 후 심사 대기(심사 행 pending)</li>
	 * <li>approved: pending에서 실제 운영자 승인 API를 불러 진열 상품을 만든다</li>
	 * <li>rejected: pending에서 심사·등록 건을 반려로 바꾼다. 반려 API(ROC-130)가 생기면 그 API로 바꾼다</li>
	 * </ul>
	 */
	@Given("D1의 상태가 {word}이고")
	public void draftStatus(String status) throws Exception {
		switch (status) {
			case "draft" -> {
			}
			case "pending" -> submitForReview();
			case "approved" -> approve(submitForReview());
			case "rejected" -> reject(submitForReview());
			default -> throw new IllegalArgumentException("이 연결 코드가 준비하지 않는 등록 상태: " + status);
		}
		assertThat(this.jdbc.queryForObject("select status from \"productDraft\" where id = ?", String.class,
				this.draftId))
			.isEqualTo(status);
	}

	/** D1의 등록 건 id. 승인 전 D1을 가리킬 수 있는 유일한 id다. */
	UUID d1DraftId() {
		return this.draftId;
	}

	/** D1의 진열 상품 id. 승인 전에는 product 행이 없어 {@code null}이다. */
	UUID d1ProductId() {
		return this.jdbc.queryForObject("select \"productId\" from \"productDraft\" where id = ?", UUID.class,
				this.draftId);
	}

	/** D1 수정본의 상품명. */
	String d1ProductName() {
		return this.jdbc.queryForObject("select name from \"productRevision\" where id = ?", String.class,
				this.revisionId);
	}

	private UUID submitForReview() {
		UUID reviewId = this.jdbc.queryForObject("""
				insert into "productReview" ("productDraftId", "productRevisionId", status) values (?, ?, 'pending')
				returning id
				""", UUID.class, this.draftId, this.revisionId);
		this.jdbc.update("update \"productDraft\" set status = 'pending' where id = ?", this.draftId);
		return reviewId;
	}

	private void approve(UUID reviewId) throws Exception {
		String operatorToken = this.tokens.issueAccessToken(insertOperator(), AccountRole.OPERATOR);
		MvcResult approved = this.mvc
			.perform(post("/api/v1/operator/product-reviews/" + reviewId + "/approve")
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + operatorToken))
			.andReturn();
		assertThat(approved.getResponse().getStatus()).as("운영자 승인").isEqualTo(200);
	}

	private void reject(UUID reviewId) {
		this.jdbc.update("""
				update "productReview" set status = 'rejected', reason = '상표가 드러납니다.', "operatorId" = ?,
				  "reviewedAt" = now()
				where id = ?
				""", insertOperator(), reviewId);
		this.jdbc.update("update \"productDraft\" set status = 'rejected' where id = ?", this.draftId);
	}

	private UUID insertOperator() {
		return this.jdbc.queryForObject("""
				insert into operator ("loginId", "passwordHash") values (?, 'unused') returning id
				""", UUID.class, "op_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
	}

	private int insertCategory(int depth, Integer parentId) {
		return this.jdbc.queryForObject("""
				insert into category (depth, "parentCategoryId", name) values (?, ?, ?) returning id
				""", Integer.class, depth, parentId, "카테고리-" + UUID.randomUUID());
	}

}
