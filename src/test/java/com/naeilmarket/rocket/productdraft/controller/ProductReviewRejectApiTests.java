package com.naeilmarket.rocket.productdraft.controller;

import java.sql.Timestamp;
import java.time.Instant;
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
import com.naeilmarket.rocket.productdraft.service.ProductReviewService.Rejected;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-130 반려(API 명세서 §7 reject)와 반려된 등록 건의 재요청(§6 submit)을 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 * 반려 사유는 앞뒤 공백을 지우고 저장하며(1~500자, 코드 포인트 기준), 재요청은 반려 뒤 새 수정본을 저장했을 때만 새 심사 대기가 된다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProductReviewRejectApiTests {

	private static final String DRAFTS = "/api/v1/product-drafts";

	private static final String REVIEWS = "/api/v1/operator/product-reviews";

	private static final String KEY = IdempotencyService.HEADER;

	private static final String REASON = "대표 이미지에 실제 브랜드 로고가 보입니다.";

	private static final String TOO_LONG_REASON = "반려 사유는 500자 이내로 입력해 주세요.";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private ProductReviewService service;

	// ===== 반려 =====

	@Test
	@DisplayName("ROC-130 반려하면 200 productReviewId·status(rejected)·productDraftStatus(rejected)이고 심사에 사유·운영자·심사 시각, 등록 건은 rejected가 된다")
	void rejectRecordsReasonAndOperator() throws Exception {
		Fixture f = fixture();
		Submitted s = submitted(f, "그래놀라바");
		UUID operatorId = insertOperator();

		reject(operatorId, s.reviewId(), REASON).andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(3))
			.andExpect(jsonPath("$.productReviewId").value(s.reviewId().toString()))
			.andExpect(jsonPath("$.status").value("rejected"))
			.andExpect(jsonPath("$.productDraftStatus").value("rejected"));

		Map<String, Object> review = reviewRow(s.reviewId());
		assertThat(review).containsEntry("status", "rejected")
			.containsEntry("reason", REASON)
			.containsEntry("operatorId", operatorId);
		Instant reviewedAt = ((Timestamp) review.get("reviewedAt")).toInstant();
		assertThat(reviewedAt).isAfter(((Timestamp) review.get("submittedAt")).toInstant());
		Map<String, Object> draft = draftRow(s.draftId());
		assertThat(draft).containsEntry("status", "rejected").containsEntry("latestProductRevisionId", s.revisionId());
		assertThat(draft.get("productId")).isNull();
		assertThat(((Timestamp) draft.get("updatedAt")).toInstant()).isEqualTo(reviewedAt);
		assertThat(productsOf(f.companyId())).isZero();
	}

	@Test
	@DisplayName("ROC-130 반려 사유는 기업의 등록 건 상세 reviews[0].reason에 그대로 보이고 운영자 목록 status=rejected로 걸러진다")
	void rejectedReasonIsVisible() throws Exception {
		Fixture f = fixture();
		Submitted s = submitted(f, "그래놀라바");
		reject(insertOperator(), s.reviewId(), REASON).andExpect(status().isOk());

		this.mvc.perform(as(get(DRAFTS + "/" + s.draftId()), f.companyId(), AccountRole.COMPANY))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("rejected"))
			.andExpect(jsonPath("$.reviews.length()").value(1))
			.andExpect(jsonPath("$.reviews[0].id").value(s.reviewId().toString()))
			.andExpect(jsonPath("$.reviews[0].status").value("rejected"))
			.andExpect(jsonPath("$.reviews[0].reason").value(REASON))
			.andExpect(jsonPath("$.reviews[0].reviewedAt").isString());

		assertThat(listIds("companyId=" + f.companyId() + "&status=rejected")).containsExactly(s.reviewId().toString());
		assertThat(listIds("companyId=" + f.companyId() + "&status=pending")).isEmpty();
		detail(s.reviewId()).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("rejected"))
			.andExpect(jsonPath("$.reason").value(REASON))
			.andExpect(jsonPath("$.reviewedAt").isString());
	}

	@Test
	@DisplayName("ROC-130 사유가 없거나(본문 없음·필드 없음·null) 빈 문자열·공백뿐이면 400 REASON_REQUIRED이고 심사·등록 건이 그대로다")
	void reasonRequired() throws Exception {
		Fixture f = fixture();
		Submitted s = submitted(f, "그래놀라바");
		UUID operatorId = insertOperator();
		MockHttpServletRequestBuilder noBody = post(rejectPath(s.reviewId()));
		MockHttpServletRequestBuilder emptyObject = post(rejectPath(s.reviewId())).contentType(MediaType.APPLICATION_JSON)
			.content("{}");
		MockHttpServletRequestBuilder nullReason = post(rejectPath(s.reviewId())).contentType(MediaType.APPLICATION_JSON)
			.content("{\"reason\":null}");

		for (MockHttpServletRequestBuilder request : List.of(noBody, emptyObject, nullReason)) {
			assertError(this.mvc.perform(as(request, operatorId, AccountRole.OPERATOR)).andReturn(), 400,
					ErrorCode.REASON_REQUIRED);
		}
		for (String blank : List.of("", " ", "   \t\n ", "　")) {
			assertError(reject(operatorId, s.reviewId(), blank).andReturn(), 400, ErrorCode.REASON_REQUIRED);
		}
		assertThat(reviewRow(s.reviewId())).containsEntry("status", "pending");
		assertThat(reviewRow(s.reviewId()).get("reason")).isNull();
		assertThat(draftRow(s.draftId())).containsEntry("status", "pending");
	}

	@Test
	@DisplayName("ROC-130 사유가 공백 제거 뒤 500자(코드 포인트)를 넘으면 400 INVALID_INPUT details.fields[reason]이고, 정확히 500자는 반려된다")
	void reasonLengthLimit() throws Exception {
		Fixture f = fixture();
		UUID operatorId = insertOperator();
		Submitted tooLong = submitted(f, "긴 사유 상품");

		MvcResult result = reject(operatorId, tooLong.reviewId(), "가".repeat(501)).andReturn();

		assertError(result, 400, ErrorCode.INVALID_INPUT);
		assertThat(JsonPath.<List<Map<String, String>>>read(body(result), "$.error.details.fields"))
			.containsExactly(Map.of("field", "reason", "reason", TOO_LONG_REASON));
		assertThat(reviewRow(tooLong.reviewId())).containsEntry("status", "pending");

		// 이모지는 UTF-16으로 2자지만 코드 포인트로는 1자다: 500개는 통과, 501개는 400.
		assertError(reject(operatorId, tooLong.reviewId(), "😀".repeat(501)).andReturn(), 400, ErrorCode.INVALID_INPUT);
		reject(operatorId, tooLong.reviewId(), "😀".repeat(500)).andExpect(status().isOk());
		assertThat(reviewRow(tooLong.reviewId())).containsEntry("reason", "😀".repeat(500));

		Submitted exact = submitted(f, "500자 사유 상품");
		String padded = "  " + "나".repeat(500) + " \n";
		reject(operatorId, exact.reviewId(), padded).andExpect(status().isOk());
		assertThat(reviewRow(exact.reviewId())).containsEntry("reason", "나".repeat(500));
	}

	@Test
	@DisplayName("ROC-130 사유는 앞뒤 공백을 지워 저장하고 가운데 공백·줄바꿈은 그대로 둔다")
	void reasonIsStripped() throws Exception {
		Fixture f = fixture();
		Submitted s = submitted(f, "그래놀라바");

		reject(insertOperator(), s.reviewId(), " \t 로고가 보입니다.\n상표를 지워 주세요.  \n").andExpect(status().isOk());

		assertThat(reviewRow(s.reviewId())).containsEntry("reason", "로고가 보입니다.\n상표를 지워 주세요.");
	}

	@Test
	@DisplayName("ROC-130 기업·소비자 토큰의 반려는 403 FORBIDDEN, 토큰이 없으면 401이고 심사가 그대로다")
	void onlyOperatorsCanReject() throws Exception {
		Fixture f = fixture();
		Submitted s = submitted(f, "그래놀라바");
		MockHttpServletRequestBuilder request = post(rejectPath(s.reviewId())).contentType(MediaType.APPLICATION_JSON)
			.content(reasonBody(REASON));

		assertError(this.mvc.perform(request).andReturn(), 401, ErrorCode.UNAUTHORIZED);
		assertError(this.mvc.perform(as(request, f.companyId(), AccountRole.COMPANY)).andReturn(), 403,
				ErrorCode.FORBIDDEN);
		assertError(this.mvc.perform(as(request, UUID.randomUUID(), AccountRole.CONSUMER)).andReturn(), 403,
				ErrorCode.FORBIDDEN);
		assertThat(reviewRow(s.reviewId())).containsEntry("status", "pending");
		assertThat(draftRow(s.draftId())).containsEntry("status", "pending");
	}

	@Test
	@DisplayName("ROC-130 없는 심사를 반려하면 404 NOT_FOUND이고, 사유 검사가 먼저라 사유가 없으면 400 REASON_REQUIRED다")
	void rejectUnknownReview() throws Exception {
		UUID operatorId = insertOperator();

		assertError(reject(operatorId, UUID.randomUUID(), REASON).andReturn(), 404, ErrorCode.NOT_FOUND);
		assertError(reject(operatorId, UUID.randomUUID(), " ").andReturn(), 400, ErrorCode.REASON_REQUIRED);
	}

	@Test
	@DisplayName("ROC-130 승인된 심사·반려된 심사를 다시 반려하면 409 REVIEW_ALREADY_DECIDED이고 처음 결과가 그대로다")
	void rejectDecidedReview() throws Exception {
		Fixture f = fixture();
		UUID operatorId = insertOperator();
		Submitted approved = submitted(f, "승인된 상품");
		approve(operatorId, approved.reviewId()).andExpect(status().isOk());
		Submitted rejected = submitted(f, "반려된 상품");
		reject(operatorId, rejected.reviewId(), "처음 사유").andExpect(status().isOk());

		assertError(reject(operatorId, approved.reviewId(), REASON).andReturn(), 409,
				ErrorCode.REVIEW_ALREADY_DECIDED);
		assertError(reject(insertOperator(), rejected.reviewId(), "두 번째 사유").andReturn(), 409,
				ErrorCode.REVIEW_ALREADY_DECIDED);

		assertThat(reviewRow(approved.reviewId())).containsEntry("status", "approved");
		assertThat(reviewRow(approved.reviewId()).get("reason")).isNull();
		assertThat(draftRow(approved.draftId())).containsEntry("status", "approved");
		assertThat(reviewRow(rejected.reviewId())).containsEntry("reason", "처음 사유")
			.containsEntry("operatorId", operatorId);
	}

	@Test
	@DisplayName("ROC-130 반려 API로 반려한 심사를 승인하면 409 REVIEW_ALREADY_DECIDED이고 진열 상품이 생기지 않는다")
	void approveAfterReject() throws Exception {
		Fixture f = fixture();
		Submitted s = submitted(f, "그래놀라바");
		UUID operatorId = insertOperator();
		reject(operatorId, s.reviewId(), REASON).andExpect(status().isOk());

		assertError(approve(operatorId, s.reviewId()).andReturn(), 409, ErrorCode.REVIEW_ALREADY_DECIDED);
		assertThat(productsOf(f.companyId())).isZero();
		assertThat(draftRow(s.draftId())).containsEntry("status", "rejected");
	}

	@Test
	@DisplayName("ROC-130 대기 중인 심사라도 등록 건이 pending이 아니면(어긋난 데이터) 409 CONFLICT이고 아무것도 바뀌지 않는다")
	void rejectDraftNotPending() throws Exception {
		Fixture f = fixture();
		for (String draftStatus : List.of("draft", "rejected")) {
			Submitted s = submitted(f, "그래놀라바");
			this.jdbc.update("update \"productDraft\" set status = ? where id = ?", draftStatus, s.draftId());

			assertError(reject(insertOperator(), s.reviewId(), REASON).andReturn(), 409, ErrorCode.CONFLICT);
			assertThat(reviewRow(s.reviewId())).containsEntry("status", "pending");
			assertThat(draftRow(s.draftId())).containsEntry("status", draftStatus);
		}
	}

	@Test
	@DisplayName("ROC-130 같은 심사에 승인과 반려가 동시에 오면 하나만 처리되고 나머지는 409 REVIEW_ALREADY_DECIDED, 심사·등록 건 상태가 서로 맞는다")
	void concurrentApproveAndReject() throws Exception {
		Fixture f = fixture();
		AuthenticatedAccount operator = new AuthenticatedAccount(insertOperator(), AccountRole.OPERATOR);
		for (int round = 0; round < 5; round++) {
			Submitted s = submitted(f, "그래놀라바-" + round);

			List<Object> results = runConcurrently(List.of(() -> this.service.approve(operator, s.reviewId()),
					() -> this.service.reject(operator, s.reviewId(), REASON)));

			assertThat(results.stream().filter((r) -> r instanceof Approved || r instanceof Rejected)).hasSize(1);
			assertThat(results.stream().filter((r) -> !(r instanceof Approved || r instanceof Rejected)))
				.singleElement()
				.isInstanceOfSatisfying(BusinessException.class,
						(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.REVIEW_ALREADY_DECIDED));
			String reviewStatus = (String) reviewRow(s.reviewId()).get("status");
			assertThat(draftRow(s.draftId())).containsEntry("status", reviewStatus);
			int products = this.jdbc.queryForObject(
					"select count(*) from product where \"publishedProductRevisionId\" = ?", Integer.class,
					s.revisionId());
			assertThat(products).isEqualTo("approved".equals(reviewStatus) ? 1 : 0);
		}
	}

	@Test
	@DisplayName("ROC-130 기업·소비자 토큰이면 사유가 비어 있어도 403 FORBIDDEN이다(역할 확인이 사유 검사보다 먼저)")
	void forbiddenBeforeReasonCheck() throws Exception {
		Fixture f = fixture();
		Submitted s = submitted(f, "그래놀라바");

		for (String reason : List.of("", "   ")) {
			MockHttpServletRequestBuilder request = post(rejectPath(s.reviewId()))
				.contentType(MediaType.APPLICATION_JSON)
				.content(reasonBody(reason));
			assertError(this.mvc.perform(as(request, f.companyId(), AccountRole.COMPANY)).andReturn(), 403,
					ErrorCode.FORBIDDEN);
			assertError(this.mvc.perform(as(request, UUID.randomUUID(), AccountRole.CONSUMER)).andReturn(), 403,
					ErrorCode.FORBIDDEN);
		}
		assertError(this.mvc.perform(as(post(rejectPath(s.reviewId())), f.companyId(), AccountRole.COMPANY))
			.andReturn(), 403, ErrorCode.FORBIDDEN);
		assertThat(reviewRow(s.reviewId())).containsEntry("status", "pending");
	}

	@Test
	@DisplayName("ROC-130 등록 건이 pending인데 진열 상품(productId)이 있으면(어긋난 데이터) 반려는 409 CONFLICT이고 아무것도 바뀌지 않는다")
	void rejectDraftWithProduct() throws Exception {
		Fixture f = fixture();
		Submitted s = submitted(f, "그래놀라바");
		UUID productId = this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", "companyId", name, price, "unitLabel", description,
				  keywords, "mainProductImageId", "publishedProductRevisionId")
				values ('upcoming', ?, ?, '그래놀라바', 3000, '120g', '기업이 쓴 상품 설명', array['그래놀라'], ?, ?) returning id
				""", UUID.class, f.leafCategoryId(), f.companyId(), f.imageId(), s.revisionId());
		this.jdbc.update("update \"productDraft\" set \"productId\" = ? where id = ?", productId, s.draftId());

		assertError(reject(insertOperator(), s.reviewId(), REASON).andReturn(), 409, ErrorCode.CONFLICT);

		Map<String, Object> review = reviewRow(s.reviewId());
		assertThat(review).containsEntry("status", "pending");
		assertThat(review.get("reason")).isNull();
		assertThat(review.get("reviewedAt")).isNull();
		assertThat(draftRow(s.draftId())).containsEntry("status", "pending").containsEntry("productId", productId);
	}

	// ===== 반려 뒤 재요청 =====

	@Test
	@DisplayName("ROC-130 반려 뒤 새 수정본 없이 새 키로 진열 요청하면 409 CONFLICT이고 심사가 늘지 않는다")
	void resubmitWithoutNewRevisionConflicts() throws Exception {
		Fixture f = fixture();
		Submitted s = submitted(f, "그래놀라바");
		reject(insertOperator(), s.reviewId(), REASON).andExpect(status().isOk());

		assertError(submit(f.companyId(), s.draftId(), "submit-" + UUID.randomUUID()).andReturn(), 409,
				ErrorCode.CONFLICT);
		assertThat(reviewsOf(s.draftId())).isEqualTo(1);
		assertThat(draftRow(s.draftId())).containsEntry("status", "rejected");
	}

	@Test
	@DisplayName("ROC-130 반려 뒤 새 수정본(pass)을 저장하고 새 키로 요청하면 201, 새 심사 대기는 새 수정본이고 운영자 상세 history에 반려 심사가 사유와 함께 있다")
	void resubmitWithNewRevision() throws Exception {
		Fixture f = fixture();
		Submitted s = submitted(f, "그래놀라바");
		reject(insertOperator(), s.reviewId(), REASON).andExpect(status().isOk());
		UUID newRevision = savedRevisionId(f, s.draftId(), "로고 지운 그래놀라바", "기업이 쓴 상품 설명");

		MvcResult result = submit(f.companyId(), s.draftId(), "submit-" + UUID.randomUUID())
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("pending"))
			.andExpect(jsonPath("$.productDraftId").value(s.draftId().toString()))
			.andReturn();

		UUID newReview = UUID.fromString(JsonPath.read(body(result), "$.productReviewId"));
		assertThat(newReview).isNotEqualTo(s.reviewId());
		assertThat(reviewRow(newReview)).containsEntry("status", "pending")
			.containsEntry("productRevisionId", newRevision);
		assertThat(reviewRow(s.reviewId())).containsEntry("status", "rejected").containsEntry("reason", REASON);
		assertThat(draftRow(s.draftId())).containsEntry("status", "pending");
		assertThat(reviewsOf(s.draftId())).isEqualTo(2);

		detail(newReview).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("pending"))
			.andExpect(jsonPath("$.revision.id").value(newRevision.toString()))
			.andExpect(jsonPath("$.revision.name").value("로고 지운 그래놀라바"))
			.andExpect(jsonPath("$.history.length()").value(1))
			.andExpect(jsonPath("$.history[0].id").value(s.reviewId().toString()))
			.andExpect(jsonPath("$.history[0].status").value("rejected"))
			.andExpect(jsonPath("$.history[0].reason").value(REASON));
	}

	@Test
	@DisplayName("ROC-130 반려 뒤 새 수정본에 금지어가 있으면(fail) 재요청은 400 CONTENT_CHECK_FAILED이고 등록 건은 rejected로 남는다")
	void resubmitWithFailingRevision() throws Exception {
		Fixture f = fixture();
		Submitted s = submitted(f, "그래놀라바");
		reject(insertOperator(), s.reviewId(), REASON).andExpect(status().isOk());
		saveRevisionApi(f, s.draftId(), "신라면 맛 그래놀라", "기업이 쓴 상품 설명").andExpect(status().isCreated())
			.andExpect(jsonPath("$.productCheck.result").value("fail"));

		MvcResult result = submit(f.companyId(), s.draftId(), "submit-" + UUID.randomUUID()).andReturn();

		assertError(result, 400, ErrorCode.CONTENT_CHECK_FAILED);
		assertThat(JsonPath.<List<String>>read(body(result), "$.error.details.hits[*].text")).containsExactly("신라면");
		assertThat(reviewsOf(s.draftId())).isEqualTo(1);
		assertThat(draftRow(s.draftId())).containsEntry("status", "rejected");
	}

	@Test
	@DisplayName("ROC-130 반려 뒤 새 수정본의 필수 정보가 비었으면(API 밖에서 들어온 수정본) 재요청은 400 REQUIRED_FIELD_MISSING이다")
	void resubmitWithMissingRequiredField() throws Exception {
		Fixture f = fixture();
		Submitted s = submitted(f, "그래놀라바");
		reject(insertOperator(), s.reviewId(), REASON).andExpect(status().isOk());
		insertRevisionRow(f, s.draftId(), 2, "그래놀라바", "");

		MvcResult result = submit(f.companyId(), s.draftId(), "submit-" + UUID.randomUUID()).andReturn();

		assertError(result, 400, ErrorCode.REQUIRED_FIELD_MISSING);
		assertThat(JsonPath.<List<String>>read(body(result), "$.error.details.fields[*].field"))
			.containsExactly("keyFeatures");
		assertThat(reviewsOf(s.draftId())).isEqualTo(1);
		assertThat(draftRow(s.draftId())).containsEntry("status", "rejected");
	}

	@Test
	@DisplayName("ROC-130 반려 전 첫 진열 요청의 키로 다시 보내면 새 수정본이 있어도 처음 201 본문을 그대로 주고 새 심사를 만들지 않는다")
	void firstKeyReplaysAfterReject() throws Exception {
		Fixture f = fixture();
		UUID draftId = insertDraft(f.companyId());
		savedRevisionId(f, draftId, "그래놀라바", "기업이 쓴 상품 설명");
		String firstKey = "submit-" + UUID.randomUUID();
		String first = body(submit(f.companyId(), draftId, firstKey).andExpect(status().isCreated()).andReturn());
		UUID firstReview = UUID.fromString(JsonPath.read(first, "$.productReviewId"));
		reject(insertOperator(), firstReview, REASON).andExpect(status().isOk());
		savedRevisionId(f, draftId, "로고 지운 그래놀라바", "기업이 쓴 상품 설명");

		String replay = body(submit(f.companyId(), draftId, firstKey).andExpect(status().isCreated()).andReturn());

		assertThat(replay).isEqualTo(first);
		assertThat(reviewsOf(draftId)).isEqualTo(1);
		assertThat(draftRow(draftId)).containsEntry("status", "rejected");
	}

	@Test
	@DisplayName("ROC-130 재요청한 심사를 승인하면 새 수정본 값으로 진열 상품이 생기고 등록 건은 approved가 된다")
	void approveResubmittedReview() throws Exception {
		Fixture f = fixture();
		Submitted s = submitted(f, "로고 있는 그래놀라바");
		UUID operatorId = insertOperator();
		reject(operatorId, s.reviewId(), REASON).andExpect(status().isOk());
		UUID newRevision = savedRevisionId(f, s.draftId(), "로고 지운 그래놀라바", "기업이 쓴 상품 설명");
		UUID newReview = UUID.fromString(JsonPath.read(body(submit(f.companyId(), s.draftId(),
				"submit-" + UUID.randomUUID())
			.andExpect(status().isCreated())
			.andReturn()), "$.productReviewId"));

		MvcResult result = approve(operatorId, newReview).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("approved"))
			.andExpect(jsonPath("$.productDraftStatus").value("approved"))
			.andReturn();

		UUID productId = UUID.fromString(JsonPath.read(body(result), "$.productId"));
		Map<String, Object> product = this.jdbc.queryForMap("select * from product where id = ?", productId);
		assertThat(product).containsEntry("name", "로고 지운 그래놀라바")
			.containsEntry("publishedProductRevisionId", newRevision)
			.containsEntry("status", "listed");
		assertThat(draftRow(s.draftId())).containsEntry("status", "approved").containsEntry("productId", productId);
		assertThat(productsOf(f.companyId())).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-130 재요청한 심사를 다시 반려하면 두 번째 사유가 남고, 그 뒤 새 수정본 없이 재요청하면 다시 409 CONFLICT다")
	void secondRejectionNeedsAnotherRevision() throws Exception {
		Fixture f = fixture();
		Submitted s = submitted(f, "그래놀라바");
		UUID operatorId = insertOperator();
		reject(operatorId, s.reviewId(), "첫 사유").andExpect(status().isOk());
		savedRevisionId(f, s.draftId(), "고친 그래놀라바", "기업이 쓴 상품 설명");
		UUID secondReview = UUID.fromString(JsonPath.read(body(submit(f.companyId(), s.draftId(),
				"submit-" + UUID.randomUUID())
			.andExpect(status().isCreated())
			.andReturn()), "$.productReviewId"));

		reject(operatorId, secondReview, "두 번째 사유").andExpect(status().isOk());

		assertError(submit(f.companyId(), s.draftId(), "submit-" + UUID.randomUUID()).andReturn(), 409,
				ErrorCode.CONFLICT);
		this.mvc.perform(as(get(DRAFTS + "/" + s.draftId()), f.companyId(), AccountRole.COMPANY))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.reviews.length()").value(2))
			.andExpect(jsonPath("$.reviews[0].reason").value("두 번째 사유"))
			.andExpect(jsonPath("$.reviews[1].reason").value("첫 사유"));

		savedRevisionId(f, s.draftId(), "또 고친 그래놀라바", "기업이 쓴 상품 설명");
		submit(f.companyId(), s.draftId(), "submit-" + UUID.randomUUID()).andExpect(status().isCreated());
		assertThat(reviewsOf(s.draftId())).isEqualTo(3);
	}

	@Test
	@DisplayName("ROC-130 심사 대기 중에 저장한 수정본 B가 최신이면 그 심사(A 대상)가 반려된 뒤 아무것도 저장하지 않고 새 키로 요청해도 201이고 새 심사 대상은 B다")
	void revisionSavedWhilePendingAllowsResubmit() throws Exception {
		Fixture f = fixture();
		Submitted s = submitted(f, "그래놀라바 A");
		UUID revisionB = savedRevisionId(f, s.draftId(), "그래놀라바 B", "기업이 쓴 상품 설명");
		reject(insertOperator(), s.reviewId(), REASON).andExpect(status().isOk());
		assertThat(reviewRow(s.reviewId())).containsEntry("productRevisionId", s.revisionId());

		MvcResult result = submit(f.companyId(), s.draftId(), "submit-" + UUID.randomUUID())
			.andExpect(status().isCreated())
			.andReturn();

		UUID newReview = UUID.fromString(JsonPath.read(body(result), "$.productReviewId"));
		assertThat(reviewRow(newReview)).containsEntry("status", "pending").containsEntry("productRevisionId", revisionB);
		assertThat(draftRow(s.draftId())).containsEntry("status", "pending")
			.containsEntry("latestProductRevisionId", revisionB);
		assertThat(reviewsOf(s.draftId())).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-130 심사 기록이 없는 rejected 등록 건(어긋난 데이터)에 진열 요청하면 409 CONFLICT이고 심사가 생기지 않는다")
	void rejectedDraftWithoutReviewConflicts() throws Exception {
		Fixture f = fixture();
		UUID draftId = insertDraft(f.companyId());
		savedRevisionId(f, draftId, "그래놀라바", "기업이 쓴 상품 설명");
		this.jdbc.update("update \"productDraft\" set status = 'rejected' where id = ?", draftId);

		assertError(submit(f.companyId(), draftId, "submit-" + UUID.randomUUID()).andReturn(), 409,
				ErrorCode.CONFLICT);
		assertThat(reviewsOf(draftId)).isZero();
		assertThat(draftRow(draftId)).containsEntry("status", "rejected");
	}

	@Test
	@DisplayName("ROC-130 반려 뒤 수정 없이 키 K로 요청해 409를 받아도 멱등 기록이 롤백돼, 수정본을 저장한 뒤 같은 K로 요청하면 201이다")
	void sameKeyAfterConflictAndRevision() throws Exception {
		Fixture f = fixture();
		Submitted s = submitted(f, "그래놀라바");
		reject(insertOperator(), s.reviewId(), REASON).andExpect(status().isOk());
		String key = "submit-" + UUID.randomUUID();

		assertError(submit(f.companyId(), s.draftId(), key).andReturn(), 409, ErrorCode.CONFLICT);
		assertThat(this.jdbc.queryForObject("""
				select count(*) from "idempotencyRecord" where "accountId" = ? and "idempotencyKey" = ?
				""", Integer.class, f.companyId(), key)).isZero();
		UUID newRevision = savedRevisionId(f, s.draftId(), "로고 지운 그래놀라바", "기업이 쓴 상품 설명");

		MvcResult result = submit(f.companyId(), s.draftId(), key).andExpect(status().isCreated()).andReturn();

		UUID newReview = UUID.fromString(JsonPath.read(body(result), "$.productReviewId"));
		assertThat(reviewRow(newReview)).containsEntry("status", "pending")
			.containsEntry("productRevisionId", newRevision);
		assertThat(reviewsOf(s.draftId())).isEqualTo(2);
	}

	// ===== 도우미 =====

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

	/** 검증을 거치지 않은 수정본 행을 넣고 최신 수정본으로 둔다(API 밖 경로로 들어온 수정본). 검사 행은 만들지 않는다. */
	private void insertRevisionRow(Fixture f, UUID draftId, int revisionNo, String name, String keyFeatures) {
		UUID revisionId = this.jdbc.queryForObject("""
				insert into "productRevision"
				  ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel", "totalAmount", "amountUnit", "keyFeatures",
				   keywords, description, "mainProductImageId")
				values (?, ?, ?, ?, 3000, '120g', 600, 'g', ?, array['그래놀라'], '기업이 쓴 상품 상세 설명', ?) returning id
				""", UUID.class, draftId, revisionNo, name, f.leafCategoryId(), keyFeatures, f.imageId());
		this.jdbc.update("update \"productDraft\" set \"latestProductRevisionId\" = ? where id = ?", revisionId,
				draftId);
	}

	/** 등록 건을 만들고 수정본 저장 API로 수정본 1개를 저장한 뒤 진열 요청까지 한다. */
	private Submitted submitted(Fixture f, String name) throws Exception {
		UUID draftId = insertDraft(f.companyId());
		UUID revisionId = savedRevisionId(f, draftId, name, "기업이 쓴 상품 설명");
		MvcResult result = submit(f.companyId(), draftId, "submit-" + UUID.randomUUID())
			.andExpect(status().isCreated())
			.andReturn();
		return new Submitted(draftId, revisionId, UUID.fromString(JsonPath.read(body(result), "$.productReviewId")));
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

	private UUID savedRevisionId(Fixture f, UUID draftId, String name, String keyFeatures) throws Exception {
		MvcResult result = saveRevisionApi(f, draftId, name, keyFeatures).andExpect(status().isCreated())
			.andExpect(jsonPath("$.productCheck.result").value("pass"))
			.andReturn();
		return UUID.fromString(JsonPath.read(body(result), "$.id"));
	}

	private ResultActions submit(UUID companyId, UUID draftId, String key) throws Exception {
		return this.mvc
			.perform(as(post(DRAFTS + "/" + draftId + "/submit").header(KEY, key), companyId, AccountRole.COMPANY));
	}

	private static String rejectPath(UUID reviewId) {
		return REVIEWS + "/" + reviewId + "/reject";
	}

	private static String reasonBody(String reason) {
		return JSON.writeValueAsString(Map.of("reason", reason));
	}

	private ResultActions reject(UUID operatorId, UUID reviewId, String reason) throws Exception {
		return this.mvc.perform(as(post(rejectPath(reviewId)), operatorId, AccountRole.OPERATOR)
			.contentType(MediaType.APPLICATION_JSON)
			.content(reasonBody(reason)));
	}

	private ResultActions approve(UUID operatorId, UUID reviewId) throws Exception {
		return this.mvc.perform(as(post(REVIEWS + "/" + reviewId + "/approve"), operatorId, AccountRole.OPERATOR));
	}

	private ResultActions detail(UUID reviewId) throws Exception {
		return this.mvc.perform(as(get(REVIEWS + "/" + reviewId), UUID.randomUUID(), AccountRole.OPERATOR));
	}

	private List<String> listIds(String query) throws Exception {
		MvcResult result = this.mvc.perform(as(get(REVIEWS + "?" + query), UUID.randomUUID(), AccountRole.OPERATOR))
			.andExpect(status().isOk())
			.andReturn();
		return JsonPath.read(body(result), "$.items[*].id");
	}

	private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, UUID accountId,
			AccountRole role) {
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.tokens.issueAccessToken(accountId, role));
	}

	/**
	 * 작업들을 각자 스레드에서 동시에 시작하고, 결과나 던진 예외를 순서대로 모은다.
	 */
	private static List<Object> runConcurrently(List<Callable<Object>> tasks) throws Exception {
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
		try {
			List<Future<Object>> futures = tasks.stream().map((task) -> pool.submit(() -> {
				start.await();
				return task.call();
			})).toList();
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

	private Map<String, Object> reviewRow(UUID reviewId) {
		return this.jdbc.queryForMap("select * from \"productReview\" where id = ?", reviewId);
	}

	private int reviewsOf(UUID draftId) {
		return this.jdbc.queryForObject("select count(*) from \"productReview\" where \"productDraftId\" = ?",
				Integer.class, draftId);
	}

	private int productsOf(UUID companyId) {
		return this.jdbc.queryForObject("select count(*) from product where \"companyId\" = ?", Integer.class,
				companyId);
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString();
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

	private record Fixture(UUID companyId, int leafCategoryId, UUID imageId) {
	}

	private record Submitted(UUID draftId, UUID revisionId, UUID reviewId) {
	}

}
