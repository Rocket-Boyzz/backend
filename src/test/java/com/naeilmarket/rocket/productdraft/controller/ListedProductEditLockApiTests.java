package com.naeilmarket.rocket.productdraft.controller;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.common.web.RequestIdFilter;
import com.naeilmarket.rocket.productdraft.service.ProductDraftService;
import com.naeilmarket.rocket.productdraft.service.ProductDraftService.RevisionInput;
import com.naeilmarket.rocket.productdraft.service.ProductDraftService.SavedRevision;
import com.naeilmarket.rocket.productdraft.service.ProductReviewService;
import com.naeilmarket.rocket.productdraft.service.ProductReviewService.Approved;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.IntNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 진열 중 수정·재심사 차단(ROC-132, BR-018·ADR-006, ADR 2026-10-29-listed-product-edit-lock)을 PostgreSQL 17(Testcontainers)까지
 * 거쳐 확인한다. 승인된 등록 건에는 수정본 저장·진열 재요청이 409 {@code PRODUCT_LISTED}이고, 진열 상품 내용은 심사 대상 수정본 그대로다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ListedProductEditLockApiTests {

	private static final String DRAFTS = "/api/v1/product-drafts";

	private static final String REVIEWS = "/api/v1/operator/product-reviews";

	private static final String REVIEWED_NAME = "심사받은 그래놀라바";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private ProductDraftService draftService;

	@Autowired
	private ProductReviewService reviewService;

	@Autowired
	private PlatformTransactionManager transactionManager;

	// ===== 수정본 저장 =====

	@Test
	@DisplayName("승인된 등록 건에 수정본을 저장하면 409 PRODUCT_LISTED이고 수정본 수·latestProductRevisionId·검사 행·진열 상품 값이 그대로다")
	void approvedDraftRejectsRevision() throws Exception {
		Fixture f = fixture();
		Listed listed = listedDraft(f);
		Map<String, Object> draftBefore = draftRow(listed.draftId());
		Map<String, Object> productBefore = productRow(listed.productId());
		int checksBefore = checksOfDraft(listed.draftId());

		assertError(saveRevision(f.companyId(), listed.draftId(), validBody(f, "진열 뒤 바꾼 이름")).andReturn(), 409,
				ErrorCode.PRODUCT_LISTED);

		assertThat(revisionsOf(listed.draftId())).isEqualTo(1);
		assertThat(draftRow(listed.draftId())).isEqualTo(draftBefore)
			.containsEntry("latestProductRevisionId", listed.revisionId())
			.containsEntry("status", "approved");
		assertThat(checksOfDraft(listed.draftId())).isEqualTo(checksBefore);
		assertThat(productRow(listed.productId())).isEqualTo(productBefore).containsEntry("name", REVIEWED_NAME);
	}

	@Test
	@DisplayName("상품을 내려도(product.status hidden) 등록 건은 approved라 수정본 저장·진열 재요청 모두 409 PRODUCT_LISTED다(재진열·재심사 없음)")
	void hiddenProductStaysLocked() throws Exception {
		Fixture f = fixture();
		Listed listed = listedDraft(f);
		this.jdbc.update("update product set status = 'hidden', \"hiddenAt\" = now() where id = ?", listed.productId());

		assertError(saveRevision(f.companyId(), listed.draftId(), validBody(f, "내린 뒤 바꾼 이름")).andReturn(), 409,
				ErrorCode.PRODUCT_LISTED);
		assertError(submit(f.companyId(), listed.draftId(), "submit-" + UUID.randomUUID()).andReturn(), 409,
				ErrorCode.PRODUCT_LISTED);

		assertThat(revisionsOf(listed.draftId())).isEqualTo(1);
		assertThat(reviewsOf(listed.draftId())).isEqualTo(1);
		assertThat(productRow(listed.productId())).containsEntry("status", "hidden").containsEntry("name", REVIEWED_NAME);
	}

	@Test
	@DisplayName("필수값이 빠진 본문(빈 객체·본문 없음)도 승인된 등록 건이면 입력 검증보다 먼저 409 PRODUCT_LISTED다")
	void listedCheckComesBeforeValidation() throws Exception {
		Fixture f = fixture();
		Listed listed = listedDraft(f);

		assertError(saveRevision(f.companyId(), listed.draftId(), Map.of()).andReturn(), 409, ErrorCode.PRODUCT_LISTED);
		assertError(this.mvc
			.perform(as(post(revisionsPath(listed.draftId())), f.companyId(), AccountRole.COMPANY)
				.contentType(MediaType.APPLICATION_JSON))
			.andReturn(), 409, ErrorCode.PRODUCT_LISTED);
		Map<String, Object> lowPrice = validBody(f, "그래놀라바");
		lowPrice.put("price", 10);
		assertError(saveRevision(f.companyId(), listed.draftId(), lowPrice).andReturn(), 409, ErrorCode.PRODUCT_LISTED);

		assertThat(revisionsOf(listed.draftId())).isEqualTo(1);
	}

	@Test
	@DisplayName("다른 기업이 승인된 등록 건에 저장하면 403 FORBIDDEN_COMPANY가 먼저이고(PRODUCT_LISTED 아님) 응답에 그 등록 건 데이터가 없다")
	void otherCompanyGetsForbiddenFirst() throws Exception {
		Fixture f = fixture();
		Listed listed = listedDraft(f);
		Fixture other = fixture();

		MvcResult result = saveRevision(other.companyId(), listed.draftId(), validBody(other, "남의 등록 건")).andReturn();

		assertError(result, 403, ErrorCode.FORBIDDEN_COMPANY);
		assertThat(body(result)).doesNotContain(listed.draftId().toString())
			.doesNotContain(listed.productId().toString())
			.doesNotContain(REVIEWED_NAME);
		assertThat(revisionsOf(listed.draftId())).isEqualTo(1);
	}

	@Test
	@DisplayName("없는 등록 건에 저장하면 404 DRAFT_NOT_FOUND다")
	void unknownDraftIsNotFound() throws Exception {
		Fixture f = fixture();

		assertError(saveRevision(f.companyId(), UUID.randomUUID(), validBody(f, "그래놀라바")).andReturn(), 404,
				ErrorCode.DRAFT_NOT_FOUND);
	}

	@Test
	@DisplayName("draft·pending·rejected 등록 건에는 기존대로 201로 저장된다(심사 대기 중 저장 허용, REVIEW_PENDING 없음)")
	void notListedDraftsAcceptRevisions() throws Exception {
		Fixture f = fixture();
		UUID draftDraft = insertDraft(f.companyId());
		UUID pendingDraft = insertDraft(f.companyId());
		addRevision(pendingDraft, f, 1, "심사 전 이름");
		submit(f.companyId(), pendingDraft, "submit-" + UUID.randomUUID()).andExpect(status().isCreated());
		UUID rejectedDraft = insertDraft(f.companyId());
		addRevision(rejectedDraft, f, 1, "반려 전 이름");
		this.jdbc.update("update \"productDraft\" set status = 'rejected' where id = ?", rejectedDraft);

		for (UUID draftId : List.of(draftDraft, pendingDraft, rejectedDraft)) {
			String statusBefore = (String) draftRow(draftId).get("status");
			MvcResult result = saveRevision(f.companyId(), draftId, validBody(f, "새로 저장한 이름"))
				.andExpect(status().isCreated())
				.andReturn();
			UUID revisionId = UUID.fromString(JsonPath.read(body(result), "$.id"));
			assertThat(draftRow(draftId)).containsEntry("latestProductRevisionId", revisionId)
				.containsEntry("status", statusBefore);
		}
		assertThat(draftRow(pendingDraft)).containsEntry("status", "pending");
	}

	@Test
	@DisplayName("심사 대기 중 저장한 뒤 승인하면 진열 상품은 심사 대상 수정본 값이고, 승인 뒤 저장은 409 PRODUCT_LISTED다")
	void saveWhilePendingThenApprove() throws Exception {
		Fixture f = fixture();
		UUID draftId = insertDraft(f.companyId());
		UUID reviewedRevision = addRevision(draftId, f, 1, REVIEWED_NAME);
		UUID reviewId = submittedReviewId(f.companyId(), draftId);
		saveRevision(f.companyId(), draftId, validBody(f, "대기 중 바꾼 이름")).andExpect(status().isCreated());

		MvcResult approved = approve(insertOperator(), reviewId).andExpect(status().isOk()).andReturn();
		UUID productId = UUID.fromString(JsonPath.read(body(approved), "$.productId"));

		assertThat(productRow(productId)).containsEntry("name", REVIEWED_NAME)
			.containsEntry("publishedProductRevisionId", reviewedRevision);
		assertError(saveRevision(f.companyId(), draftId, validBody(f, "승인 뒤 바꾼 이름")).andReturn(), 409,
				ErrorCode.PRODUCT_LISTED);
		assertThat(revisionsOf(draftId)).isEqualTo(2);
	}

	@Test
	@DisplayName("승인과 수정본 저장을 동시에 실행해도 교착 없이 끝나고, 승인 뒤 새 수정본이 생기지 않으며(409) 진열 상품은 언제나 심사 대상 수정본 값이다")
	void concurrentApproveAndSave() throws Exception {
		Fixture f = fixture();
		AuthenticatedAccount company = new AuthenticatedAccount(f.companyId(), AccountRole.COMPANY);
		AuthenticatedAccount operator = new AuthenticatedAccount(insertOperator(), AccountRole.OPERATOR);
		RevisionInput input = new RevisionInput("동시에 저장한 이름", IntNode.valueOf(f.leafCategoryId()),
				IntNode.valueOf(3000), IntNode.valueOf(600), "120g", "간편 조리", List.of("그래놀라"), "기업이 쓴 상품 설명", f.imageId().toString());

		for (int round = 0; round < 10; round++) {
			UUID draftId = insertDraft(f.companyId());
			UUID reviewedRevision = addRevision(draftId, f, 1, REVIEWED_NAME);
			UUID reviewId = submittedReviewId(f.companyId(), draftId);

			List<Object> results = runConcurrently(List.of(() -> this.reviewService.approve(operator, reviewId),
					() -> this.draftService.saveRevision(company, draftId, input)));

			assertThat(results.get(0)).isInstanceOf(Approved.class);
			UUID productId = ((Approved) results.get(0)).product().getId();
			Object saved = results.get(1);
			if (saved instanceof SavedRevision) {
				// 저장이 먼저 커밋됐다: 새 수정본은 승인 전 시각이고 진열 상품은 심사 대상 수정본 값이다.
				assertThat(revisionsOf(draftId)).isEqualTo(2);
			}
			else {
				// 승인이 먼저 커밋됐다: 저장은 approved를 읽고 409, 수정본은 늘지 않는다.
				assertThat(saved).isInstanceOfSatisfying(BusinessException.class,
						(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PRODUCT_LISTED));
				assertThat(revisionsOf(draftId)).isEqualTo(1);
				assertThat(draftRow(draftId)).containsEntry("latestProductRevisionId", reviewedRevision);
			}
			assertThat(productRow(productId)).containsEntry("name", REVIEWED_NAME)
				.containsEntry("publishedProductRevisionId", reviewedRevision);
			assertThat(this.jdbc.queryForObject("""
					select count(*) from "productRevision" r join product p on p.id = ?
					where r."productDraftId" = ? and r."createdAt" > p."listedAt"
					""", Integer.class, productId, draftId)).isZero();
		}
	}

	@Test
	@DisplayName("순서를 고정해도 같다: 승인이 등록 건 행을 잡고 있으면 저장은 기다렸다가 approved를 읽어 409, 저장이 잡고 있으면 승인은 기다렸다가 심사 대상 수정본으로 진열한다(교착 없음)")
	void approveAndSaveInEitherOrder() throws Exception {
		Fixture f = fixture();
		AuthenticatedAccount company = new AuthenticatedAccount(f.companyId(), AccountRole.COMPANY);
		AuthenticatedAccount operator = new AuthenticatedAccount(insertOperator(), AccountRole.OPERATOR);
		RevisionInput input = new RevisionInput("동시에 저장한 이름", IntNode.valueOf(f.leafCategoryId()),
				IntNode.valueOf(3000), IntNode.valueOf(600), "120g", "간편 조리", List.of("그래놀라"), "기업이 쓴 상품 설명", f.imageId().toString());

		// 승인이 먼저 커밋: 승인 트랜잭션이 심사 행 → 등록 건 행을 잡은 채 멈춘 동안 저장은 등록 건 행에서 기다린다.
		UUID approveFirstDraft = insertDraft(f.companyId());
		UUID approveFirstRevision = addRevision(approveFirstDraft, f, 1, REVIEWED_NAME);
		UUID approveFirstReview = submittedReviewId(f.companyId(), approveFirstDraft);
		List<Object> approveFirst = runHoldingFirst(() -> this.reviewService.approve(operator, approveFirstReview),
				() -> this.draftService.saveRevision(company, approveFirstDraft, input));
		assertThat(approveFirst.get(0)).isInstanceOf(Approved.class);
		assertThat(approveFirst.get(1)).isInstanceOfSatisfying(BusinessException.class,
				(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PRODUCT_LISTED));
		assertThat(revisionsOf(approveFirstDraft)).isEqualTo(1);
		assertThat(productRow(((Approved) approveFirst.get(0)).product().getId())).containsEntry("name", REVIEWED_NAME)
			.containsEntry("publishedProductRevisionId", approveFirstRevision);

		// 저장이 먼저 커밋: 저장 트랜잭션이 등록 건 행을 잡은 채 멈춘 동안 승인은 심사 행을 잡고 등록 건 행에서 기다린다.
		UUID saveFirstDraft = insertDraft(f.companyId());
		UUID saveFirstRevision = addRevision(saveFirstDraft, f, 1, REVIEWED_NAME);
		UUID saveFirstReview = submittedReviewId(f.companyId(), saveFirstDraft);
		List<Object> saveFirst = runHoldingFirst(() -> this.draftService.saveRevision(company, saveFirstDraft, input),
				() -> this.reviewService.approve(operator, saveFirstReview));
		assertThat(saveFirst.get(0)).isInstanceOf(SavedRevision.class);
		assertThat(saveFirst.get(1)).isInstanceOf(Approved.class);
		assertThat(revisionsOf(saveFirstDraft)).isEqualTo(2);
		assertThat(productRow(((Approved) saveFirst.get(1)).product().getId())).containsEntry("name", REVIEWED_NAME)
			.containsEntry("publishedProductRevisionId", saveFirstRevision);
	}

	// ===== 진열 재요청 =====

	@Test
	@DisplayName("승인된 등록 건에 새 키로 진열 요청하면 409 PRODUCT_LISTED이고 심사가 늘지 않으며, 승인 전에 보낸 같은 키 재요청은 처음 응답(201)을 재생한다")
	void submitOnListedDraft() throws Exception {
		Fixture f = fixture();
		UUID draftId = insertDraft(f.companyId());
		addRevision(draftId, f, 1, REVIEWED_NAME);
		String firstKey = "submit-" + UUID.randomUUID();
		String first = body(submit(f.companyId(), draftId, firstKey).andExpect(status().isCreated()).andReturn());
		approve(insertOperator(), UUID.fromString(JsonPath.read(first, "$.productReviewId")))
			.andExpect(status().isOk());

		assertError(submit(f.companyId(), draftId, "submit-" + UUID.randomUUID()).andReturn(), 409,
				ErrorCode.PRODUCT_LISTED);
		String replay = body(submit(f.companyId(), draftId, firstKey).andExpect(status().isCreated()).andReturn());

		assertThat(replay).isEqualTo(first);
		assertThat(reviewsOf(draftId)).isEqualTo(1);
		assertThat(draftRow(draftId)).containsEntry("status", "approved");
	}

	@Test
	@DisplayName("검사 행 없는 최신 수정본을 가진 승인된 등록 건에 진열 요청하면 첫 단계가 검사하지 않고 409 PRODUCT_LISTED, productCheck 수가 그대로다")
	void listedDraftSkipsPreSubmitCheck() throws Exception {
		Fixture f = fixture();
		UUID draftId = insertDraft(f.companyId());
		UUID revisionId = addRevision(draftId, f, 1, REVIEWED_NAME);
		UUID productId = insertProduct(f, revisionId);
		this.jdbc.update("update \"productDraft\" set status = 'approved', \"productId\" = ? where id = ?", productId,
				draftId);
		assertThat(checksOfDraft(draftId)).isZero();

		assertError(submit(f.companyId(), draftId, "submit-" + UUID.randomUUID()).andReturn(), 409,
				ErrorCode.PRODUCT_LISTED);

		assertThat(checksOfDraft(draftId)).isZero();
		assertThat(reviewsOf(draftId)).isZero();
	}

	@Test
	@DisplayName("status가 draft·pending이어도 productId가 있으면(어긋난 데이터) 진열된 것으로 보고 수정본 저장·진열 요청 모두 409 PRODUCT_LISTED다")
	void productIdAloneMeansListed() throws Exception {
		Fixture f = fixture();
		for (String draftStatus : List.of("draft", "pending")) {
			UUID draftId = insertDraft(f.companyId());
			UUID revisionId = addRevision(draftId, f, 1, REVIEWED_NAME);
			UUID productId = insertProduct(f, revisionId);
			this.jdbc.update("update \"productDraft\" set status = ?, \"productId\" = ? where id = ?", draftStatus,
					productId, draftId);

			assertError(saveRevision(f.companyId(), draftId, validBody(f, "바꾼 이름")).andReturn(), 409,
					ErrorCode.PRODUCT_LISTED);
			assertError(submit(f.companyId(), draftId, "submit-" + UUID.randomUUID()).andReturn(), 409,
					ErrorCode.PRODUCT_LISTED);

			assertThat(revisionsOf(draftId)).isEqualTo(1);
			assertThat(reviewsOf(draftId)).isZero();
			assertThat(checksOfDraft(draftId)).isZero();
			assertThat(draftRow(draftId)).containsEntry("status", draftStatus);
		}
	}

	// ===== 도우미 =====

	/** 수정본 1개로 진열 요청·승인까지 마친 등록 건. */
	private Listed listedDraft(Fixture f) throws Exception {
		UUID draftId = insertDraft(f.companyId());
		UUID revisionId = addRevision(draftId, f, 1, REVIEWED_NAME);
		UUID reviewId = submittedReviewId(f.companyId(), draftId);
		MvcResult approved = approve(insertOperator(), reviewId).andExpect(status().isOk()).andReturn();
		return new Listed(draftId, revisionId, UUID.fromString(JsonPath.read(body(approved), "$.productId")));
	}

	private Fixture fixture() {
		String loginId = "co_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		String bizRegNo = String.valueOf(ThreadLocalRandom.current().nextLong(1_000_000_000L, 10_000_000_000L));
		UUID companyId = this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash") values (?, ?, ?, 'unused')
				returning id
				""", UUID.class, "가온식품-" + UUID.randomUUID().toString().substring(0, 8), bizRegNo, loginId);
		int top = insertCategory(1, null);
		int leaf = insertCategory(3, insertCategory(2, top));
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("companyId", "imageType", "storageKey", "mimeType", "byteSize")
				values (?, 'upload', ?, 'image/png', 1024) returning id
				""", UUID.class, companyId, "images/" + UUID.randomUUID() + ".png");
		return new Fixture(companyId, leaf, imageId);
	}

	private int insertCategory(int depth, Integer parentId) {
		return this.jdbc.queryForObject("""
				insert into category (depth, "parentCategoryId", name, "naverCategoryCode") values (?, ?, ?, 'T-' || gen_random_uuid()) returning id
				""", Integer.class, depth, parentId, "카테고리-" + UUID.randomUUID());
	}

	private UUID insertOperator() {
		return this.jdbc.queryForObject("""
				insert into operator ("loginId", "passwordHash") values (?, 'unused') returning id
				""", UUID.class, "op_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
	}

	private UUID insertDraft(UUID companyId) {
		return this.jdbc.queryForObject("""
				insert into "productDraft" ("companyId", "entryPath", status) values (?, 'direct', 'draft') returning id
				""", UUID.class, companyId);
	}

	/** 수정본을 추가하고 등록 건의 최신 수정본으로 둔다. 검사 행은 진열 요청 첫 단계가 남긴다(금지어 없음 → pass). */
	private UUID addRevision(UUID draftId, Fixture f, int revisionNo, String name) {
		UUID revisionId = this.jdbc.queryForObject("""
				insert into "productRevision"
				  ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel", "totalAmount", "amountUnit", "keyFeatures",
				   keywords, description, "mainProductImageId")
				values (?, ?, ?, ?, 3000, '120g', 600, 'g', '간편 조리', array['그래놀라'], '기업이 쓴 상품 설명', ?) returning id
				""", UUID.class, draftId, revisionNo, name, f.leafCategoryId(), f.imageId());
		this.jdbc.update("update \"productDraft\" set \"latestProductRevisionId\" = ? where id = ?", revisionId,
				draftId);
		return revisionId;
	}

	/** 수정본 값으로 진열 상품 행을 직접 넣는다(승인 API를 거치지 않은 데이터). */
	private UUID insertProduct(Fixture f, UUID revisionId) {
		return this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", "companyId", name, price, "unitLabel", description,
				  keywords, "mainProductImageId", "publishedProductRevisionId")
				values ('upcoming', ?, ?, ?, 3000, '120g', '기업이 쓴 상품 설명', array['그래놀라'], ?, ?) returning id
				""", UUID.class, f.leafCategoryId(), f.companyId(), REVIEWED_NAME, f.imageId(), revisionId);
	}

	private static Map<String, Object> validBody(Fixture f, String name) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("name", name);
		body.put("categoryId", f.leafCategoryId());
		body.put("price", 3000);
		body.put("totalAmount", 600);
		body.put("unitLabel", "120g");
		body.put("keyFeatures", "간편 조리");
		body.put("keywords", List.of("그래놀라"));
		body.put("description", "기업이 쓴 상품 설명");
		body.put("mainProductImageId", f.imageId().toString());
		return body;
	}

	private static String revisionsPath(UUID draftId) {
		return DRAFTS + "/" + draftId + "/revisions";
	}

	private ResultActions saveRevision(UUID companyId, UUID draftId, Map<String, Object> body) throws Exception {
		return this.mvc.perform(as(post(revisionsPath(draftId)), companyId, AccountRole.COMPANY)
			.contentType(MediaType.APPLICATION_JSON)
			.content(JSON.writeValueAsString(body)));
	}

	private ResultActions submit(UUID companyId, UUID draftId, String key) throws Exception {
		return this.mvc.perform(as(post(DRAFTS + "/" + draftId + "/submit").header(IdempotencyService.HEADER, key),
				companyId, AccountRole.COMPANY));
	}

	private UUID submittedReviewId(UUID companyId, UUID draftId) throws Exception {
		MvcResult result = submit(companyId, draftId, "submit-" + UUID.randomUUID()).andExpect(status().isCreated())
			.andReturn();
		return UUID.fromString(JsonPath.read(body(result), "$.productReviewId"));
	}

	private ResultActions approve(UUID operatorId, UUID reviewId) throws Exception {
		return this.mvc.perform(as(post(REVIEWS + "/" + reviewId + "/approve"), operatorId, AccountRole.OPERATOR));
	}

	private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, UUID accountId,
			AccountRole role) {
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.tokens.issueAccessToken(accountId, role));
	}

	/** 작업들을 각자 스레드에서 동시에 시작하고, 작업 순서대로 결과나 던진 예외를 모은다. */
	private static List<Object> runConcurrently(List<Callable<Object>> tasks) throws Exception {
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
		try {
			List<Future<Object>> futures = new ArrayList<>();
			for (Callable<Object> task : tasks) {
				futures.add(pool.submit(() -> {
					start.await();
					return task.call();
				}));
			}
			start.countDown();
			List<Object> results = new ArrayList<>();
			for (Future<Object> future : futures) {
				try {
					results.add(future.get(30, TimeUnit.SECONDS));
				}
				catch (ExecutionException ex) {
					results.add(ex.getCause());
				}
			}
			return results;
		}
		finally {
			pool.shutdownNow();
		}
	}

	/**
	 * {@code first}를 바깥 트랜잭션 안에서 실행하고 커밋하지 않은 채(행 잠금을 쥔 채) {@code second}를 시작한다. {@code second}의 DB
	 * 세션이 {@code first}의 세션에 막힌 것({@code pg_blocking_pids})을 확인한 뒤 {@code first}를 커밋한다. 결과나 던진 예외를
	 * [first, second] 순서로 돌려준다.
	 */
	private List<Object> runHoldingFirst(Callable<Object> first, Callable<Object> second) throws Exception {
		TransactionTemplate outer = new TransactionTemplate(this.transactionManager);
		CountDownLatch firstDone = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicInteger firstPid = new AtomicInteger();
		AtomicInteger secondPid = new AtomicInteger();
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			// 서비스의 @Transactional은 바깥 트랜잭션에 참여하므로 pg_backend_pid()가 작업이 쓰는 연결의 세션이다.
			Future<Object> firstFuture = pool.submit(() -> outer.execute((status) -> {
				firstPid.set(backendPid());
				Object result = call(first);
				firstDone.countDown();
				await(release);
				return result;
			}));
			awaitOrFail(firstDone, firstFuture, "첫 작업");
			Future<Object> secondFuture = pool.submit(() -> outer.execute((status) -> {
				secondPid.set(backendPid());
				return call(second);
			}));
			awaitBlocked(secondPid, firstPid.get(), firstFuture, secondFuture);
			release.countDown();
			return List.of(resultOf(firstFuture), resultOf(secondFuture));
		}
		finally {
			release.countDown();
			pool.shutdownNow();
		}
	}

	/** 첫 작업이 잠금을 쥔 채 멈출 때까지 기다린다. 그 전에 예외로 끝났으면 원래 원인으로 실패한다. */
	private static void awaitOrFail(CountDownLatch latch, Future<Object> future, String name) throws Exception {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
		while (!latch.await(20, TimeUnit.MILLISECONDS)) {
			failIfDone(future, name);
			if (System.nanoTime() > deadline) {
				throw new AssertionError(name + "이 30초 안에 끝나지 않았다");
			}
		}
	}

	/** 두 번째 작업의 세션이 첫 작업의 세션에 막힐 때까지 기다린다(최대 10초). 어느 작업이든 먼저 끝나면 그 결과로 실패한다. */
	private void awaitBlocked(AtomicInteger secondPid, int firstPid, Future<Object> firstFuture,
			Future<Object> secondFuture) throws Exception {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (System.nanoTime() < deadline) {
			failIfDone(firstFuture, "첫 작업");
			failIfDone(secondFuture, "두 번째 작업");
			if (secondPid.get() != 0 && Boolean.TRUE.equals(this.jdbc.queryForObject(
					"select cardinality(pg_blocking_pids(?)) > 0 and ? = any(pg_blocking_pids(?))", Boolean.class,
					secondPid.get(), firstPid, secondPid.get()))) {
				return;
			}
			Thread.sleep(20);
		}
		throw new AssertionError("두 번째 작업의 세션이 첫 작업의 잠금에 막히지 않았다");
	}

	private static void failIfDone(Future<Object> future, String name) throws Exception {
		if (future.isDone()) {
			Object result = resultOf(future);
			throw new AssertionError(name + "이 잠금 대기 확인 전에 끝났다: " + result,
					(result instanceof Throwable cause) ? cause : null);
		}
	}

	private int backendPid() {
		Integer pid = this.jdbc.queryForObject("select pg_backend_pid()", Integer.class);
		return (pid != null) ? pid : 0;
	}

	private static Object call(Callable<Object> task) {
		try {
			return task.call();
		}
		catch (RuntimeException ex) {
			throw ex;
		}
		catch (Exception ex) {
			throw new IllegalStateException(ex);
		}
	}

	private static void await(CountDownLatch latch) {
		try {
			latch.await(30, TimeUnit.SECONDS);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
	}

	private static Object resultOf(Future<Object> future) throws Exception {
		try {
			return future.get(30, TimeUnit.SECONDS);
		}
		catch (ExecutionException ex) {
			return ex.getCause();
		}
	}

	private Map<String, Object> draftRow(UUID draftId) {
		return this.jdbc.queryForMap("select * from \"productDraft\" where id = ?", draftId);
	}

	private Map<String, Object> productRow(UUID productId) {
		return this.jdbc.queryForMap("""
				select "productType", "categoryId", "companyId", name, price, "unitLabel", description,
				       keywords::text as keywords, "mainProductImageId", "publishedProductRevisionId", status,
				       "listedAt", "createdAt", "updatedAt"
				from product where id = ?
				""", productId);
	}

	private int revisionsOf(UUID draftId) {
		return this.jdbc.queryForObject("select count(*) from \"productRevision\" where \"productDraftId\" = ?",
				Integer.class, draftId);
	}

	private int checksOfDraft(UUID draftId) {
		return this.jdbc.queryForObject("""
				select count(*) from "productCheck" c join "productRevision" r on r.id = c."productRevisionId"
				where r."productDraftId" = ?
				""", Integer.class, draftId);
	}

	private int reviewsOf(UUID draftId) {
		return this.jdbc.queryForObject("select count(*) from \"productReview\" where \"productDraftId\" = ?",
				Integer.class, draftId);
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString();
	}

	private static void assertError(MvcResult result, int status, ErrorCode code) throws Exception {
		assertThat(result.getResponse().getStatus()).isEqualTo(status);
		String requestId = result.getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(requestId).startsWith("req_");
		String body = body(result);
		assertThat((String) JsonPath.read(body, "$.error.code")).isEqualTo(code.name());
		assertThat((String) JsonPath.read(body, "$.error.message")).isEqualTo(code.message());
		assertThat((String) JsonPath.read(body, "$.error.requestId")).isEqualTo(requestId);
	}

	private record Fixture(UUID companyId, int leafCategoryId, UUID imageId) {
	}

	private record Listed(UUID draftId, UUID revisionId, UUID productId) {
	}

}
