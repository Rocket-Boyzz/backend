package com.naeilmarket.rocket.productdraft.controller;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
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
import com.naeilmarket.rocket.productdraft.service.ProductReviewService;
import com.naeilmarket.rocket.productdraft.service.ProductReviewService.Approved;
import com.naeilmarket.rocket.productdraft.service.ProductReviewService.Submitted;
import com.naeilmarket.rocket.productimage.TestImages;
import com.naeilmarket.rocket.productimage.service.ImageFormat;
import com.naeilmarket.rocket.productimage.storage.ImageStorage;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 진열 요청(API 명세서 §6)과 운영자 심사 목록·상세·승인(§7)을 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 * 기업·카테고리·이미지·운영자는 테스트마다 새로 넣고, 운영자 목록은 그 테스트의 기업으로 걸러 다른 테스트 데이터와 섞이지 않게 한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProductReviewApiTests {

	private static final String DRAFTS = "/api/v1/product-drafts";

	private static final String REVIEWS = "/api/v1/operator/product-reviews";

	private static final String REVIEW_COUNTS = REVIEWS + "/counts";

	private static final String KEY = IdempotencyService.HEADER;

	private static final String ISO_UTC = "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z$";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private ProductReviewService service;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@Autowired
	private ImageStorage imageStorage;

	// ===== 진열 요청 =====

	@Test
	@DisplayName("진열 요청은 201 productReviewId·productDraftId·status(pending)·message이고 심사 대기가 생기며 등록 건이 pending이 된다")
	void submitCreatesPendingReview() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);

		MvcResult result = submit(f.companyId(), draft.id(), "submit-" + UUID.randomUUID())
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.length()").value(4))
			.andExpect(jsonPath("$.productReviewId").isString())
			.andExpect(jsonPath("$.productDraftId").value(draft.id().toString()))
			.andExpect(jsonPath("$.status").value("pending"))
			.andExpect(jsonPath("$.message").value("운영자 승인 후 장보기에 진열됩니다."))
			.andReturn();

		UUID reviewId = UUID.fromString(JsonPath.read(body(result), "$.productReviewId"));
		Map<String, Object> review = this.jdbc.queryForMap("select * from \"productReview\" where id = ?", reviewId);
		assertThat(review).containsEntry("productDraftId", draft.id())
			.containsEntry("productRevisionId", draft.revisionId())
			.containsEntry("status", "pending");
		assertThat(review.get("operatorId")).isNull();
		assertThat(review.get("reviewedAt")).isNull();
		assertThat(review.get("reason")).isNull();
		Map<String, Object> row = draftRow(draft.id());
		assertThat(row).containsEntry("status", "pending");
		assertThat(row.get("productId")).isNull();
		assertThat(row.get("updatedAt")).isEqualTo(review.get("submittedAt"));
		assertThat(this.jdbc.queryForObject("""
				select count(*) from "idempotencyRecord"
				where "accountId" = ? and "requestType" = 'product_submit' and "resourceId" = ? and "accountRole" = 'company'
				""", Integer.class, f.companyId(), reviewId)).isEqualTo(1);
	}

	@Test
	@DisplayName("승인 전 등록 건에는 진열 상품이 없다(AC-07): 진열 요청만으로는 product 행이 생기지 않는다")
	void noProductBeforeApproval() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		assertThat(productsOf(f.companyId())).isZero();

		submit(f.companyId(), draft.id(), "submit-" + UUID.randomUUID()).andExpect(status().isCreated());

		assertThat(productsOf(f.companyId())).isZero();
		assertThat(this.jdbc.queryForObject("select count(*) from product where \"publishedProductRevisionId\" = ?",
				Integer.class, draft.revisionId()))
			.isZero();
		assertThat(draftRow(draft.id()).get("productId")).isNull();
	}

	@Test
	@DisplayName("같은 Idempotency-Key로 다시 요청하면 새 심사를 만들지 않고 처음과 같은 201·본문을 준다")
	void sameKeyReplaysFirstResult() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		String key = "submit-e8b3a1c4-" + UUID.randomUUID();

		String first = body(submit(f.companyId(), draft.id(), key).andExpect(status().isCreated()).andReturn());
		String second = body(submit(f.companyId(), draft.id(), key).andExpect(status().isCreated()).andReturn());

		assertThat(second).isEqualTo(first);
		assertThat(reviewsOf(draft.id())).isEqualTo(1);
		assertThat(this.jdbc.queryForObject("select count(*) from \"idempotencyRecord\" where \"accountId\" = ?",
				Integer.class, f.companyId())).isEqualTo(1);
	}

	@Test
	@DisplayName("같은 키 재요청은 그 사이 승인됐어도 처음 응답(status pending)을 그대로 준다")
	void sameKeyReplaysEvenAfterApproval() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		String key = "submit-" + UUID.randomUUID();
		String first = body(submit(f.companyId(), draft.id(), key).andExpect(status().isCreated()).andReturn());
		approve(insertOperator(), UUID.fromString(JsonPath.read(first, "$.productReviewId")))
			.andExpect(status().isOk());

		String replay = body(submit(f.companyId(), draft.id(), key).andExpect(status().isCreated()).andReturn());

		assertThat(replay).isEqualTo(first);
		assertThat(reviewsOf(draft.id())).isEqualTo(1);
	}

	@Test
	@DisplayName("같은 키를 다른 등록 건에 쓰면 409 CONFLICT(details 없음)이고 그 등록 건에는 심사가 생기지 않는다")
	void sameKeyForOtherDraftConflicts() throws Exception {
		Fixture f = fixture();
		Draft first = draftWithRevision(f, "첫 상품", null);
		Draft second = draftWithRevision(f, "둘째 상품", null);
		String key = "submit-" + UUID.randomUUID();
		submit(f.companyId(), first.id(), key).andExpect(status().isCreated());

		MvcResult result = submit(f.companyId(), second.id(), key).andReturn();

		assertError(result, 409, ErrorCode.CONFLICT);
		assertThat(body(result)).contains("\"details\":{}");
		assertThat(reviewsOf(second.id())).isZero();
		assertThat(draftRow(second.id())).containsEntry("status", "draft");
	}

	@Test
	@DisplayName("키는 계정마다 따로다: 다른 기업이 같은 키를 써도 자기 등록 건의 심사가 생긴다")
	void keysAreScopedPerAccount() throws Exception {
		Fixture a = fixture();
		Fixture b = fixture();
		Draft draftOfA = draftWithRevision(a, "A 상품", null);
		Draft draftOfB = draftWithRevision(b, "B 상품", null);
		String key = "submit-" + UUID.randomUUID();

		submit(a.companyId(), draftOfA.id(), key).andExpect(status().isCreated());
		submit(b.companyId(), draftOfB.id(), key).andExpect(status().isCreated())
			.andExpect(jsonPath("$.productDraftId").value(draftOfB.id().toString()));

		assertThat(reviewsOf(draftOfA.id())).isEqualTo(1);
		assertThat(reviewsOf(draftOfB.id())).isEqualTo(1);
	}

	@Test
	@DisplayName("Idempotency-Key가 없거나 비었거나 255자를 넘으면 400 INVALID_INPUT(fields Idempotency-Key)이고 심사가 생기지 않는다")
	void invalidIdempotencyKey() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);

		List<MockHttpServletRequestBuilder> requests = List.of(post(submitPath(draft.id())),
				post(submitPath(draft.id())).header(KEY, ""), post(submitPath(draft.id())).header(KEY, "   "),
				post(submitPath(draft.id())).header(KEY, "k".repeat(256)));
		for (MockHttpServletRequestBuilder request : requests) {
			MvcResult result = this.mvc.perform(as(request, f.companyId(), AccountRole.COMPANY)).andReturn();
			assertError(result, 400, ErrorCode.INVALID_INPUT);
			assertThat(fieldNames(result)).containsExactly(KEY);
		}
		assertThat(reviewsOf(draft.id())).isZero();
		assertThat(draftRow(draft.id())).containsEntry("status", "draft");

		submit(f.companyId(), draft.id(), "k".repeat(255)).andExpect(status().isCreated());
	}

	@Test
	@DisplayName("같은 키로 동시에 8번 요청해도 심사는 1건이고 모두 같은 productReviewId를 받는다")
	void concurrentSameKeyCreatesOneReview() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		AuthenticatedAccount account = new AuthenticatedAccount(f.companyId(), AccountRole.COMPANY);
		String key = "submit-" + UUID.randomUUID();

		List<Object> results = runConcurrently(8, () -> this.service.submit(account, draft.id(), () -> key));

		assertThat(results).allSatisfy((r) -> assertThat(r).isInstanceOf(Submitted.class));
		List<Submitted> submitted = results.stream().map(Submitted.class::cast).toList();
		assertThat(submitted.stream().map(Submitted::productReviewId).distinct()).hasSize(1);
		assertThat(submitted.stream().filter((s) -> !s.replayed())).hasSize(1);
		assertThat(reviewsOf(draft.id())).isEqualTo(1);
	}

	@Test
	@DisplayName("같은 계정·같은 키로 다른 등록 건 두 곳에 동시에 진열 요청하면 1건만 201이고 나머지는 409 CONFLICT, 심사·기록은 1건이다")
	void concurrentSameKeyOnTwoDraftsCreatesOneReview() throws Exception {
		Fixture f = fixture();
		AuthenticatedAccount account = new AuthenticatedAccount(f.companyId(), AccountRole.COMPANY);
		// 등록 건 행 잠금이 서로 달라 두 요청이 모두 Idempotency-Key 단계(advisory lock)까지 간다. 경합이 나도록 여러 번 돈다.
		for (int round = 0; round < 5; round++) {
			Draft first = draftWithRevision(f, "첫 상품", null);
			Draft second = draftWithRevision(f, "둘째 상품", null);
			String key = "submit-" + UUID.randomUUID();
			List<Draft> targets = List.of(first, second);
			AtomicInteger next = new AtomicInteger();

			List<Object> results = runConcurrently(2,
					() -> this.service.submit(account, targets.get(next.getAndIncrement()).id(), () -> key));

			assertThat(results.stream().filter(Submitted.class::isInstance)).hasSize(1);
			assertThat(results.stream().filter((r) -> !(r instanceof Submitted))).singleElement()
				.isInstanceOfSatisfying(BusinessException.class,
						(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT));
			assertThat(reviewsOf(first.id()) + reviewsOf(second.id())).isEqualTo(1);
			assertThat(this.jdbc.queryForObject("""
					select count(*) from "idempotencyRecord" where "accountId" = ? and "idempotencyKey" = ?
					""", Integer.class, f.companyId(), key)).isEqualTo(1);
		}
	}

	@Test
	@DisplayName("다른 키로 동시에 진열 요청하면 하나만 심사 대기가 되고 나머지는 409 REVIEW_ALREADY_PENDING이다")
	void concurrentDifferentKeysCreateOneReview() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		AuthenticatedAccount account = new AuthenticatedAccount(f.companyId(), AccountRole.COMPANY);

		List<Object> results = runConcurrently(6,
				() -> this.service.submit(account, draft.id(), () -> "submit-" + UUID.randomUUID()));

		assertThat(results.stream().filter(Submitted.class::isInstance)).hasSize(1);
		assertThat(results.stream().filter((r) -> !(r instanceof Submitted)))
			.hasSize(5)
			.allSatisfy((r) -> assertThat(r).isInstanceOfSatisfying(BusinessException.class,
					(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.REVIEW_ALREADY_PENDING)));
		assertThat(reviewsOf(draft.id())).isEqualTo(1);
	}

	@Test
	@DisplayName("심사 대기 중에 다른 키로 다시 요청하면 409 REVIEW_ALREADY_PENDING이다")
	void otherKeyWhilePending() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		submit(f.companyId(), draft.id(), "submit-" + UUID.randomUUID()).andExpect(status().isCreated());

		assertError(submit(f.companyId(), draft.id(), "submit-" + UUID.randomUUID()).andReturn(), 409,
				ErrorCode.REVIEW_ALREADY_PENDING);
		assertThat(reviewsOf(draft.id())).isEqualTo(1);
	}

	@Test
	@DisplayName("수정본이 없으면 400 NO_REVISION이고, 기록이 남지 않아 수정본을 저장한 뒤 같은 키로 다시 요청하면 심사가 생긴다")
	void submitWithoutRevision() throws Exception {
		Fixture f = fixture();
		UUID draftId = insertDraft(f.companyId(), "draft");
		String key = "submit-" + UUID.randomUUID();

		assertError(submit(f.companyId(), draftId, key).andReturn(), 400, ErrorCode.NO_REVISION);
		assertThat(reviewsOf(draftId)).isZero();
		assertThat(draftRow(draftId)).containsEntry("status", "draft");

		addRevision(draftId, f, 1, "그래놀라바", null);
		submit(f.companyId(), draftId, key).andExpect(status().isCreated());
		assertThat(reviewsOf(draftId)).isEqualTo(1);
	}

	// ===== 진열 요청: 필수 정보·문구 검사 (ROC-129) =====

	@Test
	@DisplayName("최신 수정본의 최신 문구 검사가 fail이면 400 CONTENT_CHECK_FAILED, details.hits에 그 검사의 hits를 주고 심사·멱등 기록이 남지 않는다")
	void submitBlockedWhenLatestCheckFails() throws Exception {
		Fixture f = fixture();
		UUID draftId = insertDraft(f.companyId(), "draft");
		saveRevisionApi(f, draftId, "신라면 맛 그래놀라", "농심 스타일").andExpect(status().isCreated())
			.andExpect(jsonPath("$.productCheck.result").value("fail"));
		String key = "submit-" + UUID.randomUUID();

		MvcResult result = submit(f.companyId(), draftId, key).andReturn();

		assertError(result, 400, ErrorCode.CONTENT_CHECK_FAILED);
		String body = body(result);
		assertThat(JsonPath.<Integer>read(body, "$.error.details.length()")).isEqualTo(1);
		assertThat(JsonPath.<List<String>>read(body, "$.error.details.hits[*].text")).containsExactly("신라면", "농심");
		assertThat(JsonPath.<List<String>>read(body, "$.error.details.hits[*].field")).containsExactly("name",
				"keyFeatures");
		assertThat(JsonPath.<List<Integer>>read(body, "$.error.details.hits[*].start")).containsExactly(0, 0);
		assertThat(JsonPath.<List<Integer>>read(body, "$.error.details.hits[*].end")).containsExactly(3, 2);
		assertThat(reviewsOf(draftId)).isZero();
		assertThat(draftRow(draftId)).containsEntry("status", "draft");
		assertThat(this.jdbc.queryForObject("select count(*) from \"idempotencyRecord\" where \"accountId\" = ?",
				Integer.class, f.companyId())).isZero();
	}

	@Test
	@DisplayName("고친 수정본을 저장하면 같은 키로 다시 요청해도 201이고 심사 대상은 고친 수정본이다(실패한 요청은 기록이 롤백돼 다시 실행된다)")
	void submitWithSameKeyAfterFix() throws Exception {
		Fixture f = fixture();
		UUID draftId = insertDraft(f.companyId(), "draft");
		saveRevisionApi(f, draftId, "신라면 맛 그래놀라", "기업이 쓴 상품 설명").andExpect(status().isCreated());
		String key = "submit-" + UUID.randomUUID();
		assertError(submit(f.companyId(), draftId, key).andReturn(), 400, ErrorCode.CONTENT_CHECK_FAILED);

		UUID fixedRevision = UUID.fromString(JsonPath.read(
				body(saveRevisionApi(f, draftId, "매콤 그래놀라", "기업이 쓴 상품 설명").andExpect(status().isCreated())
					.andExpect(jsonPath("$.productCheck.result").value("pass"))
					.andReturn()),
				"$.id"));

		MvcResult result = submit(f.companyId(), draftId, key).andExpect(status().isCreated()).andReturn();
		UUID reviewId = UUID.fromString(JsonPath.read(body(result), "$.productReviewId"));
		assertThat(this.jdbc.queryForObject("select \"productRevisionId\" from \"productReview\" where id = ?",
				UUID.class, reviewId)).isEqualTo(fixedRevision);
		assertThat(reviewsOf(draftId)).isEqualTo(1);
	}

	@Test
	@DisplayName("고친 수정본을 저장한 뒤 새 키로 요청해도 201이다")
	void submitWithNewKeyAfterFix() throws Exception {
		Fixture f = fixture();
		UUID draftId = insertDraft(f.companyId(), "draft");
		saveRevisionApi(f, draftId, "그래놀라", "CJ 제일 스타일").andExpect(status().isCreated());
		assertError(submit(f.companyId(), draftId, "submit-" + UUID.randomUUID()).andReturn(), 400,
				ErrorCode.CONTENT_CHECK_FAILED);

		saveRevisionApi(f, draftId, "그래놀라", "CJK 폰트처럼 바삭한 식감").andExpect(status().isCreated())
			.andExpect(jsonPath("$.productCheck.result").value("pass"));

		submit(f.companyId(), draftId, "submit-" + UUID.randomUUID()).andExpect(status().isCreated());
		assertThat(reviewsOf(draftId)).isEqualTo(1);
	}

	@Test
	@DisplayName("이전 수정본의 검사가 fail이어도 최신 수정본의 최신 검사가 pass면 201이다")
	void onlyLatestRevisionCounts() throws Exception {
		Fixture f = fixture();
		UUID draftId = insertDraft(f.companyId(), "draft");
		saveRevisionApi(f, draftId, "농심 그래놀라", "기업이 쓴 상품 설명").andExpect(status().isCreated());
		saveRevisionApi(f, draftId, "그래놀라", "기업이 쓴 상품 설명").andExpect(status().isCreated());

		submit(f.companyId(), draftId, "submit-" + UUID.randomUUID()).andExpect(status().isCreated());
		assertThat(reviewsOf(draftId)).isEqualTo(1);
	}

	@Test
	@DisplayName("같은 수정본에 검사가 여러 번 있으면 가장 최근 검사로 판단한다")
	void latestCheckOfRevisionCounts() throws Exception {
		Fixture f = fixture();
		Draft passedLater = draftWithRevision(f, "그래놀라바", null);
		insertCheck(passedLater.revisionId(), "fail", Instant.parse("2026-10-20T00:00:00Z"));
		insertCheck(passedLater.revisionId(), "pass", Instant.parse("2026-10-20T00:01:00Z"));
		Draft failedLater = draftWithRevision(f, "그래놀라바", null);
		insertCheck(failedLater.revisionId(), "pass", Instant.parse("2026-10-20T00:00:00Z"));
		insertCheck(failedLater.revisionId(), "fail", Instant.parse("2026-10-20T00:01:00Z"));

		submit(f.companyId(), passedLater.id(), "submit-" + UUID.randomUUID()).andExpect(status().isCreated());
		assertError(submit(f.companyId(), failedLater.id(), "submit-" + UUID.randomUUID()).andReturn(), 400,
				ErrorCode.CONTENT_CHECK_FAILED);
	}

	@Test
	@DisplayName("검사 행이 없는 수정본(ROC-129 이전 저장)은 진열 요청 때 검사한다: 금지어가 있으면 400이어도 fail 검사 행이 남는다")
	void uncheckedRevisionIsCheckedOnSubmit() throws Exception {
		Fixture f = fixture();
		UUID draftId = insertDraft(f.companyId(), "draft");
		UUID revisionId = insertRevisionRow(draftId, 1, "신 라 면 그래놀라", "120g", "간편 조리", "상품 상세 설명",
				f.imageId());
		assertThat(checksOf(revisionId)).isZero();

		MvcResult result = submit(f.companyId(), draftId, "submit-" + UUID.randomUUID()).andReturn();

		assertError(result, 400, ErrorCode.CONTENT_CHECK_FAILED);
		assertThat(JsonPath.<List<String>>read(body(result), "$.error.details.hits[*].text"))
			.containsExactly("신 라 면");
		assertThat(this.jdbc.queryForMap(
				"select result, hits::text as hits from \"productCheck\" where \"productRevisionId\" = ?", revisionId))
			.containsEntry("result", "fail");
		assertThat(reviewsOf(draftId)).isZero();

		// 다시 요청해도 검사 행을 새로 만들지 않고 남은 검사로 판단한다.
		assertError(submit(f.companyId(), draftId, "submit-" + UUID.randomUUID()).andReturn(), 400,
				ErrorCode.CONTENT_CHECK_FAILED);
		assertThat(checksOf(revisionId)).isEqualTo(1);
	}

	@Test
	@DisplayName("검사 행이 없는 수정본에 금지어가 없으면 진열 요청 때 pass 검사 행을 남기고 201이다")
	void uncheckedCleanRevisionPassesOnSubmit() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		assertThat(checksOf(draft.revisionId())).isZero();

		submit(f.companyId(), draft.id(), "submit-" + UUID.randomUUID()).andExpect(status().isCreated());

		assertThat(this.jdbc.queryForObject("select result from \"productCheck\" where \"productRevisionId\" = ?",
				String.class, draft.revisionId())).isEqualTo("pass");
	}

	@Test
	@DisplayName("방어 코드: 첫 단계 뒤 검사 없는 수정본이 최신이 되면 진열 요청 트랜잭션에서 검사한다(fail이면 400이고 검사 행도 함께 롤백, pass면 행이 남고 심사가 생긴다)")
	void submitStepChecksRevisionWithoutCheck() {
		Fixture f = fixture();
		AuthenticatedAccount account = new AuthenticatedAccount(f.companyId(), AccountRole.COMPANY);
		ProductReviewService target = AopTestUtils.getTargetObject(this.service);
		TransactionTemplate transaction = new TransactionTemplate(this.transactionManager);
		// 첫 단계(검사 행 남기기)를 건너뛰고 본 단계만 실행해, 두 단계 사이에 API 밖 경로로 최신 수정본이 바뀐 경우를 흉내 낸다.
		UUID bannedDraft = insertDraft(f.companyId(), "draft");
		UUID bannedRevision = insertRevisionRow(bannedDraft, 1, "농심 그래놀라", "120g", "간편 조리", "상품 상세 설명",
				f.imageId());

		assertThatThrownBy(() -> transaction
			.execute((status) -> target.doSubmit(account, bannedDraft, () -> "submit-" + UUID.randomUUID())))
			.isInstanceOfSatisfying(BusinessException.class,
					(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONTENT_CHECK_FAILED));
		assertThat(checksOf(bannedRevision)).isZero();
		assertThat(reviewsOf(bannedDraft)).isZero();

		Draft clean = draftWithRevision(f, "그래놀라바", null);
		Submitted submitted = transaction
			.execute((status) -> target.doSubmit(account, clean.id(), () -> "submit-" + UUID.randomUUID()));
		assertThat(submitted).isNotNull();
		assertThat(this.jdbc.queryForObject("select result from \"productCheck\" where \"productRevisionId\" = ?",
				String.class, clean.revisionId())).isEqualTo("pass");
		assertThat(reviewsOf(clean.id())).isEqualTo(1);
	}

	@Test
	@DisplayName("다른 기업의 진열 요청은 403이고, 검사 행이 없는 수정본이어도 검사 행을 만들지 않는다")
	void otherCompanySubmitDoesNotCheck() throws Exception {
		Fixture owner = fixture();
		Fixture other = fixture();
		Draft draft = draftWithRevision(owner, "그래놀라바", null);

		assertError(submit(other.companyId(), draft.id(), "submit-" + UUID.randomUUID()).andReturn(), 403,
				ErrorCode.FORBIDDEN_COMPANY);

		assertThat(checksOf(draft.revisionId())).isZero();
	}

	@Test
	@DisplayName("최신 수정본의 필수 텍스트가 비었으면 400 REQUIRED_FIELD_MISSING(빠진 항목 모두)이고 문구 검사보다 먼저다")
	void requiredTextMissingOnSubmit() throws Exception {
		Fixture f = fixture();
		UUID draftId = insertDraft(f.companyId(), "draft");
		// 금지어가 있는 핵심 특징도 넣지만 필수값 확인이 먼저다.
		insertRevisionRow(draftId, 1, "   ", "", "농심 스타일", "상품 상세 설명", f.imageId());

		MvcResult result = submit(f.companyId(), draftId, "submit-" + UUID.randomUUID()).andReturn();

		assertError(result, 400, ErrorCode.REQUIRED_FIELD_MISSING);
		assertThat(fieldNames(result)).containsExactly("name", "unitLabel");
		assertThat(reviewsOf(draftId)).isZero();
	}

	@Test
	@DisplayName("ROC-172: 최신 수정본의 핵심 특징(keyFeatures)·상품 상세 설명(description)이 공백뿐이면 진열 요청은 400 REQUIRED_FIELD_MISSING(둘 다)이다")
	void keyFeaturesAndDescriptionMissingOnSubmit() throws Exception {
		Fixture f = fixture();
		UUID draftId = insertDraft(f.companyId(), "draft");
		insertRevisionRow(draftId, 1, "그래놀라바", "120g", " \t", "", f.imageId());

		MvcResult result = submit(f.companyId(), draftId, "submit-" + UUID.randomUUID()).andReturn();

		assertError(result, 400, ErrorCode.REQUIRED_FIELD_MISSING);
		assertThat(fieldNames(result)).containsExactly("keyFeatures", "description");
		assertThat(reviewsOf(draftId)).isZero();
	}

	@Test
	@DisplayName("ROC-180: 최신 수정본에 전체 중량(totalAmount)이 없으면(V8 전에 저장한 수정본) 진열 요청은 400 REQUIRED_FIELD_MISSING(totalAmount)이다")
	void totalAmountMissingOnSubmit() throws Exception {
		Fixture f = fixture();
		UUID draftId = insertDraft(f.companyId(), "draft");
		UUID revisionId = insertRevisionRow(draftId, 1, "그래놀라바", "120g", "간편 조리", "상품 상세 설명", f.imageId());
		this.jdbc.update("update \"productRevision\" set \"totalAmount\" = null, \"amountUnit\" = null where id = ?",
				revisionId);

		MvcResult result = submit(f.companyId(), draftId, "submit-" + UUID.randomUUID()).andReturn();

		assertError(result, 400, ErrorCode.REQUIRED_FIELD_MISSING);
		assertThat(fieldNames(result)).containsExactly("totalAmount");
		assertThat(reviewsOf(draftId)).isZero();
	}

	@Test
	@DisplayName("ROC-180: 진열 요청 필수 정보 재확인의 fields 순서는 name·totalAmount·unitLabel·keyFeatures·description이다")
	void submitMissingFieldOrderIncludesTotalAmount() throws Exception {
		Fixture f = fixture();
		UUID draftId = insertDraft(f.companyId(), "draft");
		UUID revisionId = insertRevisionRow(draftId, 1, " ", "", " ", "", f.imageId());
		this.jdbc.update("update \"productRevision\" set \"totalAmount\" = null, \"amountUnit\" = null where id = ?",
				revisionId);

		MvcResult result = submit(f.companyId(), draftId, "submit-" + UUID.randomUUID()).andReturn();

		assertError(result, 400, ErrorCode.REQUIRED_FIELD_MISSING);
		assertThat(fieldNames(result)).containsExactly("name", "totalAmount", "unitLabel", "keyFeatures",
				"description");
	}

	@Test
	@DisplayName("최신 수정본의 대표 이미지가 다른 기업 이미지면 400 REQUIRED_FIELD_MISSING(mainProductImageId)이다")
	void otherCompanyImageOnSubmit() throws Exception {
		Fixture f = fixture();
		Fixture other = fixture();
		UUID draftId = insertDraft(f.companyId(), "draft");
		insertRevisionRow(draftId, 1, "그래놀라바", "120g", "간편 조리", "상품 상세 설명", other.imageId());

		MvcResult result = submit(f.companyId(), draftId, "submit-" + UUID.randomUUID()).andReturn();

		assertError(result, 400, ErrorCode.REQUIRED_FIELD_MISSING);
		assertThat(fieldNames(result)).containsExactly("mainProductImageId");
		assertThat(body(result)).doesNotContain(other.imageId().toString());
		assertThat(reviewsOf(draftId)).isZero();
	}

	@Test
	@DisplayName("상태 조건(409)이 문구 검사보다 먼저다: 심사 대기 중이면 검사가 fail이어도 409 REVIEW_ALREADY_PENDING")
	void statusConflictBeforeContentCheck() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		insertCheck(draft.revisionId(), "fail", Instant.parse("2026-10-20T00:00:00Z"));
		this.jdbc.update("update \"productDraft\" set status = 'pending' where id = ?", draft.id());

		assertError(submit(f.companyId(), draft.id(), "submit-" + UUID.randomUUID()).andReturn(), 409,
				ErrorCode.REVIEW_ALREADY_PENDING);
	}

	@Test
	@DisplayName("승인된 등록 건에 다시 진열 요청하면 409 PRODUCT_LISTED(진열 중 재심사 없음, ROC-132)이고 심사가 늘지 않는다")
	void submitApprovedDraftIsListed() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		UUID reviewId = submittedReviewId(f, draft);
		approve(insertOperator(), reviewId).andExpect(status().isOk());

		assertError(submit(f.companyId(), draft.id(), "submit-" + UUID.randomUUID()).andReturn(), 409,
				ErrorCode.PRODUCT_LISTED);
		assertThat(reviewsOf(draft.id())).isEqualTo(1);
	}

	@Test
	@DisplayName("반려된 등록 건에 반려 뒤 새 수정본 없이(가장 최근 심사의 수정본이 최신) 다시 진열 요청하면 409 CONFLICT다(ROC-130)")
	void submitRejectedDraftConflicts() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		this.jdbc.update("update \"productDraft\" set status = 'rejected' where id = ?", draft.id());
		insertReview(draft.id(), draft.revisionId(), "rejected", "브랜드명이 보입니다.", Instant.now());

		assertError(submit(f.companyId(), draft.id(), "submit-" + UUID.randomUUID()).andReturn(), 409,
				ErrorCode.CONFLICT);
		assertThat(reviewsOf(draft.id())).isEqualTo(1);
		assertThat(draftRow(draft.id())).containsEntry("status", "rejected");
	}

	@Test
	@DisplayName("기업 B가 A의 등록 건에 진열 요청하면 헤더가 없어도 403 FORBIDDEN_COMPANY이고 A의 데이터가 응답에 없으며 심사가 생기지 않는다")
	void otherCompanyCannotSubmit() throws Exception {
		Fixture a = fixture();
		Fixture b = fixture();
		Draft draftOfA = draftWithRevision(a, "기업A-비공개-상품명", null);

		for (MockHttpServletRequestBuilder request : List.of(
				post(submitPath(draftOfA.id())).header(KEY, "submit-" + UUID.randomUUID()),
				post(submitPath(draftOfA.id())))) {
			MvcResult result = this.mvc.perform(as(request, b.companyId(), AccountRole.COMPANY)).andReturn();
			assertError(result, 403, ErrorCode.FORBIDDEN_COMPANY);
			assertThat(body(result)).contains("\"details\":{}")
				.doesNotContain("기업A-비공개-상품명")
				.doesNotContain(draftOfA.revisionId().toString());
		}
		assertThat(reviewsOf(draftOfA.id())).isZero();
		assertThat(draftRow(draftOfA.id())).containsEntry("status", "draft");
		assertThat(this.jdbc.queryForObject("select count(*) from \"idempotencyRecord\" where \"accountId\" = ?",
				Integer.class, b.companyId())).isZero();
	}

	@Test
	@DisplayName("없는 등록 건에 진열 요청하면 헤더가 없어도 404 DRAFT_NOT_FOUND다")
	void submitUnknownDraft() throws Exception {
		Fixture f = fixture();

		assertError(submit(f.companyId(), UUID.randomUUID(), "submit-" + UUID.randomUUID()).andReturn(), 404,
				ErrorCode.DRAFT_NOT_FOUND);
		assertError(this.mvc.perform(as(post(submitPath(UUID.randomUUID())), f.companyId(), AccountRole.COMPANY))
			.andReturn(), 404, ErrorCode.DRAFT_NOT_FOUND);
	}

	@Test
	@DisplayName("소비자·운영자 토큰의 진열 요청은 403 FORBIDDEN, 토큰이 없으면 401이고 심사가 생기지 않는다")
	void onlyCompaniesCanSubmit() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		MockHttpServletRequestBuilder request = post(submitPath(draft.id())).header(KEY, "submit-" + UUID.randomUUID());

		assertError(this.mvc.perform(request).andReturn(), 401, ErrorCode.UNAUTHORIZED);
		for (AccountRole role : new AccountRole[] { AccountRole.CONSUMER, AccountRole.OPERATOR }) {
			assertError(this.mvc.perform(as(request, UUID.randomUUID(), role)).andReturn(), 403, ErrorCode.FORBIDDEN);
		}
		assertThat(reviewsOf(draft.id())).isZero();
	}

	// ===== 승인 =====

	@Test
	@DisplayName("승인하면 200 productReviewId·status·productDraftStatus·productId·listedAt을 주고 진열 상품이 수정본 값으로 생긴다")
	void approveCreatesListedProduct() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", "운영 화면에 쓸 소개문");
		UUID reviewId = submittedReviewId(f, draft);
		UUID operatorId = insertOperator();

		MvcResult result = approve(operatorId, reviewId).andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(5))
			.andExpect(jsonPath("$.productReviewId").value(reviewId.toString()))
			.andExpect(jsonPath("$.status").value("approved"))
			.andExpect(jsonPath("$.productDraftStatus").value("approved"))
			.andExpect(jsonPath("$.productId").isString())
			.andExpect(jsonPath("$.listedAt").value(org.hamcrest.Matchers.matchesPattern(ISO_UTC)))
			.andReturn();

		UUID productId = UUID.fromString(JsonPath.read(body(result), "$.productId"));
		Instant listedAt = Instant.parse(JsonPath.read(body(result), "$.listedAt"));
		Map<String, Object> product = this.jdbc.queryForMap("select * from product where id = ?", productId);
		assertThat(product).containsEntry("productType", "upcoming")
			.containsEntry("categoryId", f.leafCategoryId())
			.containsEntry("companyId", f.companyId())
			.containsEntry("name", "그래놀라바")
			.containsEntry("price", 3000)
			.containsEntry("unitLabel", "120g")
			.containsEntry("description", "운영 화면에 쓸 소개문")
			.containsEntry("mainProductImageId", f.imageId())
			.containsEntry("publishedProductRevisionId", draft.revisionId())
			.containsEntry("status", "listed");
		assertThat(productKeywords(productId)).containsExactly("그래놀라", "간식");
		assertThat(((Timestamp) product.get("listedAt")).toInstant()).isEqualTo(listedAt);
		assertThat(product.get("createdAt")).isEqualTo(product.get("listedAt"));
		assertThat(product.get("updatedAt")).isEqualTo(product.get("listedAt"));

		Map<String, Object> review = this.jdbc.queryForMap("select * from \"productReview\" where id = ?", reviewId);
		assertThat(review).containsEntry("status", "approved").containsEntry("operatorId", operatorId);
		assertThat(((Timestamp) review.get("reviewedAt")).toInstant()).isEqualTo(listedAt);
		assertThat(review.get("reason")).isNull();
		Map<String, Object> row = draftRow(draft.id());
		assertThat(row).containsEntry("status", "approved").containsEntry("productId", productId);
		assertThat(((Timestamp) row.get("updatedAt")).toInstant()).isEqualTo(listedAt);
	}

	@Test
	@DisplayName("진열 상품에는 회사명·사업자등록번호가 없다: 표에 브랜드·회사명 컬럼이 없고 값에도 옮기지 않는다(BR-003)")
	void productDoesNotCarryCompanyName() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		approve(insertOperator(), submittedReviewId(f, draft)).andExpect(status().isOk());

		List<String> columns = this.jdbc.queryForList("""
				select column_name from information_schema.columns where table_schema = 'public' and table_name = 'product'
				""", String.class);
		assertThat(columns).noneMatch((c) -> c.toLowerCase().contains("brand"))
			.noneMatch((c) -> c.toLowerCase().contains("bizregno"))
			.noneMatch((c) -> c.toLowerCase().contains("companyname"));
		Map<String, Object> product = this.jdbc.queryForMap("select * from product where \"companyId\" = ?",
				f.companyId());
		Map<String, Object> company = this.jdbc.queryForMap("select name, \"bizRegNo\" from company where id = ?",
				f.companyId());
		assertThat(product.values()).noneMatch((v) -> String.valueOf(v).contains((String) company.get("name")))
			.noneMatch((v) -> String.valueOf(v).contains((String) company.get("bizRegNo")));
	}

	@Test
	@DisplayName("ROC-172: 승인하면 product.description은 수정본 description 그대로이고(대체 규칙 없음) 핵심 특징(keyFeatures)은 진열 상품에 옮기지 않는다")
	void approveCopiesDescriptionOnly() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", "수정본에 쓴 상품 상세 설명");

		MvcResult result = approve(insertOperator(), submittedReviewId(f, draft)).andExpect(status().isOk())
			.andReturn();

		UUID productId = UUID.fromString(JsonPath.read(body(result), "$.productId"));
		Map<String, Object> product = this.jdbc.queryForMap("select * from product where id = ?", productId);
		assertThat(product).containsEntry("description", "수정본에 쓴 상품 상세 설명")
			.doesNotContainKey("keyFeatures");
		assertThat(product.values()).noneMatch((v) -> String.valueOf(v).contains("간편 조리"));
	}

	@Test
	@DisplayName("ROC-180: 승인하면 product.totalAmount·amountUnit은 심사 대상 수정본 값 그대로다")
	void approveCopiesTotalAmountAndUnit() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		this.jdbc.update("update \"productRevision\" set \"totalAmount\" = 750.5, \"amountUnit\" = 'ml' where id = ?",
				draft.revisionId());

		MvcResult result = approve(insertOperator(), submittedReviewId(f, draft)).andExpect(status().isOk())
			.andReturn();

		UUID productId = UUID.fromString(JsonPath.read(body(result), "$.productId"));
		Map<String, Object> product = this.jdbc.queryForMap(
				"select \"totalAmount\", \"amountUnit\" from product where id = ?", productId);
		assertThat((BigDecimal) product.get("totalAmount")).isEqualByComparingTo("750.5");
		assertThat(product).containsEntry("amountUnit", "ml");
	}

	@Test
	@DisplayName("V8 전 수정본(전체 중량 없음)이 심사 대기 중이면 상세는 null로 주고, 승인은 막지 않고 진열 상품의 두 칸을 비운다")
	void approvesRevisionWithoutTotalAmount() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		UUID reviewId = submittedReviewId(f, draft);
		// 진열 요청은 totalAmount를 재확인하므로, V8 전에 대기 중이던 심사를 흉내 내려고 요청 뒤에 비운다.
		this.jdbc.update("update \"productRevision\" set \"totalAmount\" = null, \"amountUnit\" = null where id = ?",
				draft.revisionId());

		detail(reviewId).andExpect(status().isOk())
			.andExpect(jsonPath("$.revision.totalAmount").value(org.hamcrest.Matchers.nullValue()))
			.andExpect(jsonPath("$.revision.amountUnit").value(org.hamcrest.Matchers.nullValue()));
		MvcResult result = approve(insertOperator(), reviewId).andExpect(status().isOk()).andReturn();

		UUID productId = UUID.fromString(JsonPath.read(body(result), "$.productId"));
		Map<String, Object> product = this.jdbc.queryForMap(
				"select \"totalAmount\", \"amountUnit\" from product where id = ?", productId);
		assertThat(product.get("totalAmount")).isNull();
		assertThat(product.get("amountUnit")).isNull();
	}

	@Test
	@DisplayName("진열 요청 뒤 수정본이 더 저장돼도 승인은 심사 대상 수정본의 값으로 진열한다")
	void approveUsesReviewedRevision() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "심사받은 이름", null);
		UUID reviewId = submittedReviewId(f, draft);
		addRevision(draft.id(), f, 2, "나중에 바꾼 이름", null);

		MvcResult result = approve(insertOperator(), reviewId).andExpect(status().isOk()).andReturn();

		UUID productId = UUID.fromString(JsonPath.read(body(result), "$.productId"));
		Map<String, Object> product = this.jdbc.queryForMap("select * from product where id = ?", productId);
		assertThat(product).containsEntry("name", "심사받은 이름")
			.containsEntry("publishedProductRevisionId", draft.revisionId());
	}

	@Test
	@DisplayName("이미 승인한 심사를 다시 승인하면 409 REVIEW_ALREADY_DECIDED이고 진열 상품은 하나다")
	void secondApprovalIsRejected() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		UUID reviewId = submittedReviewId(f, draft);
		UUID operatorId = insertOperator();
		approve(operatorId, reviewId).andExpect(status().isOk());

		assertError(approve(operatorId, reviewId).andReturn(), 409, ErrorCode.REVIEW_ALREADY_DECIDED);
		assertThat(productsOf(f.companyId())).isEqualTo(1);
	}

	@Test
	@DisplayName("반려된 심사를 승인하면 409 REVIEW_ALREADY_DECIDED이고 진열 상품이 생기지 않는다")
	void approvingRejectedReviewIsRejected() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		this.jdbc.update("update \"productDraft\" set status = 'rejected' where id = ?", draft.id());
		UUID reviewId = insertReview(draft.id(), draft.revisionId(), "rejected", "브랜드명이 보입니다.", Instant.now());

		assertError(approve(insertOperator(), reviewId).andReturn(), 409, ErrorCode.REVIEW_ALREADY_DECIDED);
		assertThat(productsOf(f.companyId())).isZero();
	}

	@Test
	@DisplayName("대기 중인 심사라도 등록 건이 pending이 아니면(어긋난 데이터) 409 CONFLICT이고 진열 상품이 생기지 않는다")
	void approveRejectsDraftNotPending() throws Exception {
		Fixture f = fixture();
		for (String draftStatus : List.of("draft", "rejected")) {
			Draft draft = draftWithRevision(f, "그래놀라바", null);
			this.jdbc.update("update \"productDraft\" set status = ? where id = ?", draftStatus, draft.id());
			UUID reviewId = insertReview(draft.id(), draft.revisionId(), "pending", null, Instant.now());

			assertError(approve(insertOperator(), reviewId).andReturn(), 409, ErrorCode.CONFLICT);
			assertThat(this.jdbc.queryForObject("select status from \"productReview\" where id = ?", String.class,
					reviewId)).isEqualTo("pending");
			assertThat(draftRow(draft.id())).containsEntry("status", draftStatus);
		}
		assertThat(productsOf(f.companyId())).isZero();
	}

	@Test
	@DisplayName("같은 심사를 동시에 4번 승인해도 하나만 성공하고 진열 상품은 하나다")
	void concurrentApprovalsCreateOneProduct() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		UUID reviewId = submittedReviewId(f, draft);
		AuthenticatedAccount operator = new AuthenticatedAccount(insertOperator(), AccountRole.OPERATOR);

		List<Object> results = runConcurrently(4, () -> this.service.approve(operator, reviewId));

		assertThat(results.stream().filter(Approved.class::isInstance)).hasSize(1);
		assertThat(results.stream().filter((r) -> !(r instanceof Approved)))
			.hasSize(3)
			.allSatisfy((r) -> assertThat(r).isInstanceOfSatisfying(BusinessException.class,
					(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.REVIEW_ALREADY_DECIDED)));
		assertThat(productsOf(f.companyId())).isEqualTo(1);
	}

	@Test
	@DisplayName("없는 심사를 승인하면 404 NOT_FOUND다")
	void approveUnknownReview() throws Exception {
		assertError(approve(insertOperator(), UUID.randomUUID()).andReturn(), 404, ErrorCode.NOT_FOUND);
	}

	@Test
	@DisplayName("기업·소비자 토큰의 승인은 403 FORBIDDEN, 토큰이 없으면 401이고 진열 상품이 생기지 않는다")
	void onlyOperatorsCanApprove() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		UUID reviewId = submittedReviewId(f, draft);
		MockHttpServletRequestBuilder request = post(REVIEWS + "/" + reviewId + "/approve");

		assertError(this.mvc.perform(request).andReturn(), 401, ErrorCode.UNAUTHORIZED);
		assertError(this.mvc.perform(as(request, f.companyId(), AccountRole.COMPANY)).andReturn(), 403,
				ErrorCode.FORBIDDEN);
		assertError(this.mvc.perform(as(request, UUID.randomUUID(), AccountRole.CONSUMER)).andReturn(), 403,
				ErrorCode.FORBIDDEN);
		assertThat(productsOf(f.companyId())).isZero();
		assertThat(draftRow(draft.id())).containsEntry("status", "pending");
	}

	// ===== 운영자 목록 =====

	@Test
	@DisplayName("운영자 목록은 submittedAt 내림차순이고 항목은 id·company{id,name}·productName·status·submittedAt이다")
	void listShowsCompanyNameAndProductName() throws Exception {
		Fixture f = fixture();
		Draft older = draftWithRevision(f, "먼저 낸 상품", null);
		Draft newer = draftWithRevision(f, "나중에 낸 상품", null);
		Instant base = Instant.parse("2026-10-20T00:00:00Z");
		UUID olderReview = insertReview(older.id(), older.revisionId(), "approved", null, base);
		UUID newerReview = insertReview(newer.id(), newer.revisionId(), "pending", null, base.plusSeconds(60));

		MvcResult result = listReviews("companyId=" + f.companyId()).andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(2))
			.andExpect(jsonPath("$.nextCursor").isEmpty())
			.andExpect(jsonPath("$.items.length()").value(2))
			.andExpect(jsonPath("$.items[0].length()").value(5))
			.andExpect(jsonPath("$.items[0].id").value(newerReview.toString()))
			.andExpect(jsonPath("$.items[0].company.length()").value(2))
			.andExpect(jsonPath("$.items[0].company.id").value(f.companyId().toString()))
			.andExpect(jsonPath("$.items[0].company.name").value(f.companyName()))
			.andExpect(jsonPath("$.items[0].productName").value("나중에 낸 상품"))
			.andExpect(jsonPath("$.items[0].status").value("pending"))
			.andExpect(jsonPath("$.items[0].submittedAt").value(org.hamcrest.Matchers.matchesPattern(ISO_UTC)))
			.andExpect(jsonPath("$.items[1].id").value(olderReview.toString()))
			.andExpect(jsonPath("$.items[1].status").value("approved"))
			.andReturn();

		assertThat(body(result)).doesNotContain("bizRegNo");
	}

	@Test
	@DisplayName("status·companyId로 거르고 다른 기업의 심사는 나오지 않는다")
	void listFiltersByStatusAndCompany() throws Exception {
		Fixture a = fixture();
		Fixture b = fixture();
		Draft pendingOfA = draftWithRevision(a, "A 대기", null);
		Draft rejectedOfA = draftWithRevision(a, "A 반려", null);
		Draft pendingOfB = draftWithRevision(b, "B 대기", null);
		UUID pendingReviewOfA = insertReview(pendingOfA.id(), pendingOfA.revisionId(), "pending", null,
				Instant.now());
		UUID rejectedReviewOfA = insertReview(rejectedOfA.id(), rejectedOfA.revisionId(), "rejected", "사유",
				Instant.now());
		insertReview(pendingOfB.id(), pendingOfB.revisionId(), "pending", null, Instant.now());

		assertThat(itemIds(listReviews("companyId=" + a.companyId() + "&status=pending").andExpect(status().isOk())
			.andReturn())).containsExactly(pendingReviewOfA.toString());
		assertThat(itemIds(listReviews("companyId=" + a.companyId() + "&status=rejected").andExpect(status().isOk())
			.andReturn())).containsExactly(rejectedReviewOfA.toString());
		assertThat(itemIds(listReviews("companyId=" + a.companyId() + "&status=approved").andExpect(status().isOk())
			.andReturn())).isEmpty();
		assertThat(itemIds(listReviews("companyId=" + a.companyId() + "&status=").andExpect(status().isOk())
			.andReturn())).containsExactlyInAnyOrder(pendingReviewOfA.toString(), rejectedReviewOfA.toString());
	}

	@Test
	@DisplayName("size=1과 cursor로 끝까지 넘기면 submittedAt이 같은 심사도 id 내림차순으로 빠짐·반복 없이 나온다")
	void listPaginatesWithCursor() throws Exception {
		Fixture f = fixture();
		Instant base = Instant.parse("2026-10-21T00:00:00Z");
		List<UUID> expected = new ArrayList<>();
		UUID newest = insertReview(draftWithRevision(f, "상품3", null), "pending", base.plusSeconds(120));
		UUID tieA = insertReview(draftWithRevision(f, "상품2a", null), "approved", base.plusSeconds(60));
		UUID tieB = insertReview(draftWithRevision(f, "상품2b", null), "approved", base.plusSeconds(60));
		UUID oldest = insertReview(draftWithRevision(f, "상품1", null), "approved", base);
		expected.add(newest);
		expected.addAll((tieA.toString().compareTo(tieB.toString()) > 0) ? List.of(tieA, tieB) : List.of(tieB, tieA));
		expected.add(oldest);

		List<String> seen = new ArrayList<>();
		String cursor = null;
		for (int page = 0; page < 10; page++) {
			String query = "companyId=" + f.companyId() + "&size=1" + ((cursor != null) ? "&cursor=" + cursor : "");
			MvcResult result = listReviews(query).andExpect(status().isOk()).andReturn();
			seen.addAll(itemIds(result));
			cursor = JsonPath.read(body(result), "$.nextCursor");
			if (cursor == null) {
				break;
			}
		}

		assertThat(seen).containsExactlyElementsOf(expected.stream().map(UUID::toString).toList());
	}

	@Test
	@DisplayName("size를 생략하면 20개, size=100까지 받고, 틀린 status·companyId·cursor·size는 모두 400 INVALID_INPUT fields다")
	void listValidatesParameters() throws Exception {
		Fixture f = fixture();
		for (int i = 0; i < 21; i++) {
			insertReview(draftWithRevision(f, "상품" + i, null), "approved", Instant.now());
		}
		MvcResult firstPage = listReviews("companyId=" + f.companyId()).andExpect(status().isOk())
			.andExpect(jsonPath("$.items.length()").value(20))
			.andReturn();
		assertThat((String) JsonPath.read(body(firstPage), "$.nextCursor")).isNotBlank();
		listReviews("companyId=" + f.companyId() + "&size=100").andExpect(status().isOk())
			.andExpect(jsonPath("$.items.length()").value(21))
			.andExpect(jsonPath("$.nextCursor").isEmpty());

		MvcResult result = listReviews("status=draft&companyId=not-a-uuid&cursor=%21%21&size=101").andReturn();
		assertError(result, 400, ErrorCode.INVALID_INPUT);
		assertThat(fieldNames(result)).containsExactlyInAnyOrder("status", "companyId", "cursor", "size");
		assertError(listReviews("size=0").andReturn(), 400, ErrorCode.INVALID_INPUT);
	}

	@Test
	@DisplayName("기업·소비자 토큰의 운영자 목록·상세는 403 FORBIDDEN이고 회사명이 응답에 없다")
	void onlyOperatorsCanReadReviews() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		UUID reviewId = submittedReviewId(f, draft);

		for (MockHttpServletRequestBuilder request : List.of(get(REVIEWS), get(REVIEWS + "/" + reviewId))) {
			assertError(this.mvc.perform(request).andReturn(), 401, ErrorCode.UNAUTHORIZED);
			for (AccountRole role : new AccountRole[] { AccountRole.COMPANY, AccountRole.CONSUMER }) {
				UUID accountId = (role == AccountRole.COMPANY) ? f.companyId() : UUID.randomUUID();
				MvcResult result = this.mvc.perform(as(request, accountId, role)).andReturn();
				assertError(result, 403, ErrorCode.FORBIDDEN);
				assertThat(body(result)).doesNotContain(f.companyName());
			}
		}
	}

	// ===== 운영자 상태별 건수 (ROC-176) =====
	// 건수는 전체 심사를 세므로, 건수를 비교하는 테스트는 테스트 트랜잭션 안에서 기존 심사를 지우고 시작한다(끝나면 롤백).

	@Test
	@Transactional
	@DisplayName("ROC-176: 건수는 productReview.status별 { pending, approved, rejected } 세 필드다")
	void countsByStatus() throws Exception {
		clearReviews();
		Fixture f = fixture();
		Instant base = Instant.parse("2026-10-24T00:00:00Z");
		insertReview(draftWithRevision(f, "대기1", null), "pending", base);
		insertReview(draftWithRevision(f, "대기2", null), "pending", base);
		insertReview(draftWithRevision(f, "승인", null), "approved", base);
		Draft rejectedTwice = draftWithRevision(f, "두 번 반려", null);
		insertReview(rejectedTwice, "rejected", base);
		insertReview(rejectedTwice, "rejected", base.plusSeconds(60));
		insertReview(draftWithRevision(f, "반려", null), "rejected", base);

		counts().andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(3))
			.andExpect(jsonPath("$.pending").value(2))
			.andExpect(jsonPath("$.approved").value(1))
			.andExpect(jsonPath("$.rejected").value(3));
	}

	@Test
	@Transactional
	@DisplayName("ROC-176: 상태별 건수는 목록 API의 같은 status 결과 수와 같고, 합은 status 없는 목록 결과 수와 같다")
	void countsMatchListByStatus() throws Exception {
		clearReviews();
		Fixture a = fixture();
		Fixture b = fixture();
		Instant base = Instant.parse("2026-10-25T00:00:00Z");
		insertReview(draftWithRevision(a, "A 대기", null), "pending", base);
		insertReview(draftWithRevision(b, "B 대기", null), "pending", base);
		insertReview(draftWithRevision(b, "B 대기2", null), "pending", base);
		insertReview(draftWithRevision(a, "A 승인", null), "approved", base);
		insertReview(draftWithRevision(b, "B 반려", null), "rejected", base);

		MvcResult counts = counts().andExpect(status().isOk()).andReturn();
		int total = 0;
		for (String reviewStatus : List.of("pending", "approved", "rejected")) {
			int count = JsonPath.read(body(counts), "$." + reviewStatus);
			assertThat(listedCount("status=" + reviewStatus)).as(reviewStatus).isEqualTo(count);
			total += count;
		}
		assertThat(listedCount("")).isEqualTo(total).isEqualTo(5);
	}

	@Test
	@Transactional
	@DisplayName("ROC-176: 심사가 없는 상태도 0으로 내보낸다")
	void countsIncludeZeroStatuses() throws Exception {
		clearReviews();
		counts().andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(3))
			.andExpect(jsonPath("$.pending").value(0))
			.andExpect(jsonPath("$.approved").value(0))
			.andExpect(jsonPath("$.rejected").value(0));

		insertReview(draftWithRevision(fixture(), "대기", null), "pending", Instant.now());
		counts().andExpect(status().isOk())
			.andExpect(jsonPath("$.pending").value(1))
			.andExpect(jsonPath("$.approved").value(0))
			.andExpect(jsonPath("$.rejected").value(0));
	}

	@Test
	@DisplayName("ROC-176: 건수는 토큰 없으면 401 UNAUTHORIZED, 기업·소비자는 403 FORBIDDEN이다")
	void onlyOperatorsCanReadCounts() throws Exception {
		assertError(this.mvc.perform(get(REVIEW_COUNTS)).andReturn(), 401, ErrorCode.UNAUTHORIZED);
		for (AccountRole role : new AccountRole[] { AccountRole.COMPANY, AccountRole.CONSUMER }) {
			assertError(this.mvc.perform(as(get(REVIEW_COUNTS), UUID.randomUUID(), role)).andReturn(), 403,
					ErrorCode.FORBIDDEN);
		}
	}

	@Test
	@DisplayName("ROC-176: /counts는 상세 경로 /{productReviewId}의 uuid 변환에 걸리지 않고, 상세 경로는 그대로다")
	void countsPathDoesNotHitDetail() throws Exception {
		counts().andExpect(status().isOk()).andExpect(jsonPath("$.pending").isNumber());

		assertError(detail(UUID.randomUUID()).andReturn(), 404, ErrorCode.NOT_FOUND);
		Fixture f = fixture();
		UUID reviewId = insertReview(draftWithRevision(f, "그래놀라바", null), "pending", Instant.now());
		detail(reviewId).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(reviewId.toString()));
	}

	// ===== 운영자 상세 =====

	@Test
	@DisplayName("운영자 상세는 심사 대상 수정본 전체·대표 이미지·최신 문구 검사·회사명·이전 심사 이력을 준다")
	void detailShowsEverythingForReview() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", "소개문");
		Instant base = Instant.parse("2026-10-22T00:00:00Z");
		UUID earlier = insertReview(draft.id(), draft.revisionId(), "rejected", "브랜드명이 보입니다.", base);
		this.jdbc.update("update \"productDraft\" set status = 'pending' where id = ?", draft.id());
		UUID current = insertReview(draft.id(), draft.revisionId(), "pending", null, base.plusSeconds(3600));
		insertCheck(draft.revisionId(), "fail", base.minusSeconds(60));
		insertCheck(draft.revisionId(), "pass", base.minusSeconds(30));

		MvcResult result = detail(current).andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(11))
			.andExpect(jsonPath("$.id").value(current.toString()))
			.andExpect(jsonPath("$.status").value("pending"))
			.andExpect(jsonPath("$.submittedAt").value(org.hamcrest.Matchers.matchesPattern(ISO_UTC)))
			.andExpect(jsonPath("$.reviewedAt").isEmpty())
			.andExpect(jsonPath("$.reason").isEmpty())
			.andExpect(jsonPath("$.company.id").value(f.companyId().toString()))
			.andExpect(jsonPath("$.company.name").value(f.companyName()))
			.andExpect(jsonPath("$.productDraftId").value(draft.id().toString()))
			.andExpect(jsonPath("$.revision.length()").value(13))
			.andExpect(jsonPath("$.revision.id").value(draft.revisionId().toString()))
			.andExpect(jsonPath("$.revision.revisionNo").value(1))
			.andExpect(jsonPath("$.revision.name").value("그래놀라바"))
			.andExpect(jsonPath("$.revision.categoryId").value(f.leafCategoryId()))
			.andExpect(jsonPath("$.revision.price").value(3000))
			.andExpect(jsonPath("$.revision.totalAmount").value(600))
			.andExpect(jsonPath("$.revision.amountUnit").value("g"))
			.andExpect(jsonPath("$.revision.unitLabel").value("120g"))
			.andExpect(jsonPath("$.revision.keyFeatures").value("간편 조리 / 닭가슴살 사용"))
			.andExpect(jsonPath("$.revision.companyDescription").doesNotExist())
			.andExpect(jsonPath("$.revision.keywords[0]").value("그래놀라"))
			.andExpect(jsonPath("$.revision.description").value("소개문"))
			.andExpect(jsonPath("$.revision.mainProductImageId").value(f.imageId().toString()))
			.andExpect(jsonPath("$.mainProductImage.length()").value(4))
			.andExpect(jsonPath("$.mainProductImage.id").value(f.imageId().toString()))
			.andExpect(jsonPath("$.mainProductImage.mimeType").value("image/png"))
			.andExpect(jsonPath("$.mainProductImage.byteSize").value(1024))
			.andExpect(jsonPath("$.mainProductImage.url").value(this.imageStorage.publicUrl(storageKeyOf(f.imageId()))))
			.andExpect(jsonPath("$.latestProductCheck.result").value("pass"))
			.andExpect(jsonPath("$.history.length()").value(1))
			.andExpect(jsonPath("$.history[0].length()").value(5))
			.andExpect(jsonPath("$.history[0].id").value(earlier.toString()))
			.andExpect(jsonPath("$.history[0].status").value("rejected"))
			.andExpect(jsonPath("$.history[0].reason").value("브랜드명이 보입니다."))
			.andReturn();

		assertThat(body(result)).doesNotContain("bizRegNo").doesNotContain("storageKey");
	}

	@Test
	@DisplayName("ROC-175: 상세 mainProductImage.url은 같은 이미지의 업로드(POST /product-images) 201 응답 url과 같다")
	void detailImageUrlMatchesUploadResponse() throws Exception {
		Fixture f = fixture();
		MvcResult uploaded = this.mvc
			.perform(multipart("/api/v1/product-images")
				.file(new MockMultipartFile("file", "photo.png", "image/png", TestImages.of(ImageFormat.PNG)))
				.header(HttpHeaders.AUTHORIZATION,
						"Bearer " + this.tokens.issueAccessToken(f.companyId(), AccountRole.COMPANY)))
			.andExpect(status().isCreated())
			.andReturn();
		UUID uploadedImageId = UUID.fromString(JsonPath.read(body(uploaded), "$.id"));
		String uploadedUrl = JsonPath.read(body(uploaded), "$.url");
		Fixture withUploaded = new Fixture(f.companyId(), f.companyName(), f.leafCategoryId(), uploadedImageId);
		Draft draft = draftWithRevision(withUploaded, "그래놀라바", null);
		UUID reviewId = insertReview(draft, "pending", Instant.now());

		detail(reviewId).andExpect(status().isOk())
			.andExpect(jsonPath("$.mainProductImage.id").value(uploadedImageId.toString()))
			.andExpect(jsonPath("$.mainProductImage.url").value(uploadedUrl));
	}

	@Test
	@DisplayName("상세 history는 이 심사보다 먼저 제출된 심사만(submittedAt이 같으면 id가 작은 것) 최근 것부터 준다")
	void detailHistoryHasOnlyEarlierReviews() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		Instant base = Instant.parse("2026-10-23T00:00:00Z");
		UUID first = insertReview(draft.id(), draft.revisionId(), "rejected", "사유1", base);
		UUID tieA = insertReview(draft.id(), draft.revisionId(), "rejected", "사유2", base.plusSeconds(30));
		UUID tieB = insertReview(draft.id(), draft.revisionId(), "rejected", "사유3", base.plusSeconds(30));
		UUID last = insertReview(draft.id(), draft.revisionId(), "pending", null, base.plusSeconds(120));
		boolean aIsLarger = tieA.toString().compareTo(tieB.toString()) > 0;
		UUID tieLarger = aIsLarger ? tieA : tieB;
		UUID tieSmaller = aIsLarger ? tieB : tieA;

		assertThat(historyIds(last)).containsExactly(tieLarger.toString(), tieSmaller.toString(), first.toString());
		assertThat(historyIds(tieLarger)).containsExactly(tieSmaller.toString(), first.toString());
		assertThat(historyIds(tieSmaller)).containsExactly(first.toString());
		assertThat(historyIds(first)).isEmpty();
	}

	@Test
	@DisplayName("심사 대상 수정본에 문구 검사가 없으면 latestProductCheck는 null, 다른 심사가 없으면 history는 빈 목록이다")
	void detailWithoutCheckAndHistory() throws Exception {
		Fixture f = fixture();
		Draft draft = draftWithRevision(f, "그래놀라바", null);
		UUID reviewId = submittedReviewId(f, draft);
		// 진열 요청이 남긴 검사 행을 지워 검사가 없는 수정본을 흉내 낸다.
		this.jdbc.update("delete from \"productCheck\" where \"productRevisionId\" = ?", draft.revisionId());

		detail(reviewId).andExpect(status().isOk())
			.andExpect(jsonPath("$.latestProductCheck").isEmpty())
			.andExpect(jsonPath("$.history").isEmpty())
			.andExpect(jsonPath("$.revision.description").value("기업이 쓴 상품 상세 설명"));
	}

	@Test
	@DisplayName("없는 심사 상세는 404 NOT_FOUND다")
	void detailOfUnknownReview() throws Exception {
		assertError(detail(UUID.randomUUID()).andReturn(), 404, ErrorCode.NOT_FOUND);
	}

	// ===== 도우미 =====

	private Fixture fixture() {
		String companyName = "가온식품-" + UUID.randomUUID().toString().substring(0, 8);
		String loginId = "co_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		String bizRegNo = String.valueOf(ThreadLocalRandom.current().nextLong(1_000_000_000L, 10_000_000_000L));
		UUID companyId = this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash") values (?, ?, ?, 'unused')
				returning id
				""", UUID.class, companyName, bizRegNo, loginId);
		int top = insertCategory(1, null);
		int middle = insertCategory(2, top);
		int leaf = insertCategory(3, middle);
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("companyId", "imageType", "storageKey", "mimeType", "byteSize")
				values (?, 'upload', ?, 'image/png', 1024) returning id
				""", UUID.class, companyId, "images/" + UUID.randomUUID() + ".png");
		return new Fixture(companyId, companyName, leaf, imageId);
	}

	private String storageKeyOf(UUID imageId) {
		return this.jdbc.queryForObject("select \"storageKey\" from \"productImage\" where id = ?", String.class,
				imageId);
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

	private UUID insertDraft(UUID companyId, String status) {
		return this.jdbc.queryForObject("""
				insert into "productDraft" ("companyId", "entryPath", status) values (?, 'direct', ?) returning id
				""", UUID.class, companyId, status);
	}

	/**
	 * 수정본을 추가하고 등록 건의 최신 수정본으로 둔다. 수정본 저장 API와 같은 값(가격 3000, 120g, 키워드 2개)이다.
	 * {@code description}이 {@code null}이면 기본 상품 상세 설명을 넣는다(V7부터 NOT NULL, ROC-172).
	 */
	private UUID addRevision(UUID draftId, Fixture f, int revisionNo, String name, String description) {
		UUID revisionId = this.jdbc.queryForObject("""
				insert into "productRevision"
				  ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel", "totalAmount", "amountUnit", "keyFeatures",
				   keywords, description, "mainProductImageId")
				values (?, ?, ?, ?, 3000, '120g', 600, 'g', '간편 조리 / 닭가슴살 사용', array['그래놀라','간식'],
				  coalesce(?, '기업이 쓴 상품 상세 설명'), ?) returning id
				""", UUID.class, draftId, revisionNo, name, f.leafCategoryId(), description, f.imageId());
		this.jdbc.update("update \"productDraft\" set \"latestProductRevisionId\" = ? where id = ?", revisionId,
				draftId);
		return revisionId;
	}

	/**
	 * 검증을 거치지 않은 수정본 행을 넣고 최신 수정본으로 둔다(ROC-129 이전에 저장됐거나 저장 뒤 바뀐 데이터). 검사 행은 만들지 않는다.
	 */
	private UUID insertRevisionRow(UUID draftId, int revisionNo, String name, String unitLabel,
			String keyFeatures, String description, UUID imageId) {
		int top = insertCategory(1, null);
		int leaf = insertCategory(3, insertCategory(2, top));
		UUID revisionId = this.jdbc.queryForObject("""
				insert into "productRevision"
				  ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel", "totalAmount", "amountUnit", "keyFeatures",
				   keywords, description, "mainProductImageId")
				values (?, ?, ?, ?, 3000, ?, 600, 'g', ?, array['그래놀라'], ?, ?) returning id
				""", UUID.class, draftId, revisionNo, name, leaf, unitLabel, keyFeatures, description, imageId);
		this.jdbc.update("update \"productDraft\" set \"latestProductRevisionId\" = ? where id = ?", revisionId,
				draftId);
		return revisionId;
	}

	/** 수정본 저장 API(문구 검사 포함)로 저장한다. 상품 상세 설명은 금지어 없는 고정 값이다. */
	private ResultActions saveRevisionApi(Fixture f, UUID draftId, String name, String keyFeatures)
			throws Exception {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("name", name);
		body.put("categoryId", f.leafCategoryId());
		body.put("price", 3000);
		body.put("totalAmount", 600);
		body.put("unitLabel", "120g");
		body.put("keyFeatures", keyFeatures);
		body.put("keywords", List.of("그래놀라"));
		body.put("description", "기업이 쓴 상품 상세 설명");
		body.put("mainProductImageId", f.imageId().toString());
		return this.mvc.perform(as(post(DRAFTS + "/" + draftId + "/revisions"), f.companyId(), AccountRole.COMPANY)
			.contentType(MediaType.APPLICATION_JSON)
			.content(JSON.writeValueAsString(body)));
	}

	private int checksOf(UUID revisionId) {
		return this.jdbc.queryForObject("select count(*) from \"productCheck\" where \"productRevisionId\" = ?",
				Integer.class, revisionId);
	}

	private Draft draftWithRevision(Fixture f, String name, String description) {
		UUID draftId = insertDraft(f.companyId(), "draft");
		return new Draft(draftId, addRevision(draftId, f, 1, name, description));
	}

	private UUID insertReview(UUID draftId, UUID revisionId, String status, String reason, Instant submittedAt) {
		Timestamp reviewedAt = "pending".equals(status) ? null : Timestamp.from(submittedAt.plusSeconds(600));
		String effectiveReason = ("rejected".equals(status) && reason == null) ? "반려 사유" : reason;
		return this.jdbc.queryForObject("""
				insert into "productReview" ("productDraftId", "productRevisionId", "submittedAt", status, reason, "reviewedAt")
				values (?, ?, ?, ?, ?, ?) returning id
				""", UUID.class, draftId, revisionId, Timestamp.from(submittedAt), status, effectiveReason, reviewedAt);
	}

	private UUID insertReview(Draft draft, String status, Instant submittedAt) {
		return insertReview(draft.id(), draft.revisionId(), status, null, submittedAt);
	}

	private void insertCheck(UUID revisionId, String result, Instant checkedAt) {
		this.jdbc.update("""
				insert into "productCheck" ("productRevisionId", result, hits, "checkedAt") values (?, ?, '[]'::jsonb, ?)
				""", revisionId, result, Timestamp.from(checkedAt));
	}

	private UUID submittedReviewId(Fixture f, Draft draft) throws Exception {
		MvcResult result = submit(f.companyId(), draft.id(), "submit-" + UUID.randomUUID())
			.andExpect(status().isCreated())
			.andReturn();
		return UUID.fromString(JsonPath.read(body(result), "$.productReviewId"));
	}

	private List<String> historyIds(UUID reviewId) throws Exception {
		return JsonPath.read(body(detail(reviewId).andExpect(status().isOk()).andReturn()), "$.history[*].id");
	}

	private static String submitPath(UUID draftId) {
		return DRAFTS + "/" + draftId + "/submit";
	}

	private ResultActions submit(UUID companyId, UUID draftId, String key) throws Exception {
		return this.mvc.perform(as(post(submitPath(draftId)).header(KEY, key), companyId, AccountRole.COMPANY));
	}

	private ResultActions approve(UUID operatorId, UUID reviewId) throws Exception {
		return this.mvc.perform(as(post(REVIEWS + "/" + reviewId + "/approve"), operatorId, AccountRole.OPERATOR));
	}

	private ResultActions listReviews(String query) throws Exception {
		return this.mvc.perform(as(get(REVIEWS + "?" + query), UUID.randomUUID(), AccountRole.OPERATOR));
	}

	private ResultActions detail(UUID reviewId) throws Exception {
		return this.mvc.perform(as(get(REVIEWS + "/" + reviewId), UUID.randomUUID(), AccountRole.OPERATOR));
	}

	private ResultActions counts() throws Exception {
		return this.mvc.perform(as(get(REVIEW_COUNTS), UUID.randomUUID(), AccountRole.OPERATOR));
	}

	/** 목록 API를 size=100으로 끝까지 넘겨 항목 수를 센다. */
	private int listedCount(String query) throws Exception {
		int count = 0;
		String cursor = null;
		do {
			String page = query + "&size=100" + ((cursor != null) ? "&cursor=" + cursor : "");
			MvcResult result = listReviews(page).andExpect(status().isOk()).andReturn();
			count += JsonPath.<List<Object>>read(body(result), "$.items").size();
			cursor = JsonPath.read(body(result), "$.nextCursor");
		}
		while (cursor != null);
		return count;
	}

	/** 테스트 트랜잭션 안에서만 부른다. 다른 테이블은 productReview를 참조하지 않는다. */
	private void clearReviews() {
		this.jdbc.update("delete from \"productReview\"");
	}

	private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, UUID accountId,
			AccountRole role) {
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.tokens.issueAccessToken(accountId, role));
	}

	/**
	 * 같은 작업을 여러 스레드에서 동시에 시작하고, 결과나 던진 예외를 모은다.
	 */
	private static List<Object> runConcurrently(int threads, Callable<Object> task) throws Exception {
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Future<Object>> futures = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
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

	private Map<String, Object> draftRow(UUID draftId) {
		return this.jdbc.queryForMap("select * from \"productDraft\" where id = ?", draftId);
	}

	private int reviewsOf(UUID draftId) {
		return this.jdbc.queryForObject("select count(*) from \"productReview\" where \"productDraftId\" = ?",
				Integer.class, draftId);
	}

	private int productsOf(UUID companyId) {
		return this.jdbc.queryForObject("select count(*) from product where \"companyId\" = ?", Integer.class,
				companyId);
	}

	private List<String> productKeywords(UUID productId) {
		String[] keywords = this.jdbc.queryForObject("select keywords from product where id = ?",
				(rs, rowNum) -> (String[]) rs.getArray(1).getArray(), productId);
		return Arrays.asList(keywords);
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

	private record Fixture(UUID companyId, String companyName, int leafCategoryId, UUID imageId) {
	}

	private record Draft(UUID id, UUID revisionId) {
	}

}
