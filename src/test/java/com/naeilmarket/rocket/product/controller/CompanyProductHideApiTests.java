package com.naeilmarket.rocket.product.controller;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.common.web.RequestIdFilter;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-131 상품 내리기(FR-048, ADR-006, ADR 2026-11-02-product-hide)를 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다.
 * 기업이 자사 진열 상품을 {@code PATCH /company/products/{productId}} {@code {"status":"hidden"}}으로 내리면 장보기 목록·검색·상세에서
 * 빠지고, 이후 행동 이벤트·가상 주문을 받지 않으며, 내리기 전에 쌓인 이벤트·주문은 그대로 남는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CompanyProductHideApiTests {

	private static final String COMPANY_PRODUCTS = "/api/v1/company/products";

	private static final String PRODUCTS = "/api/v1/products";

	private static final String EVENTS = "/api/v1/events";

	private static final String VIRTUAL_ORDERS = "/api/v1/virtual-orders";

	private static final String DRAFTS = "/api/v1/product-drafts";

	private static final String HIDDEN_BODY = "{\"status\":\"hidden\"}";

	// 이 API에서 새로 생긴 오류 코드. 메시지는 assertError가 ErrorCode에서 이름으로 찾아 비교한다.
	private static final String INVALID_STATUS = "INVALID_STATUS";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	// ===== 내리기 =====

	@Test
	@DisplayName("ROC-131: 자사 진열 상품을 내리면 200 { id, name, price, status: hidden, listedAt, productDraftId }이고 DB status가 hidden이 된다")
	void hidesOwnProduct() throws Exception {
		Fixture f = fixture();
		Listed listed = listedProduct(f);
		Map<String, Object> before = productRow(listed.productId());

		MvcResult result = hide(f.companyId(), listed.productId()).andExpect(status().isOk()).andReturn();

		String body = body(result);
		Map<String, Object> response = JsonPath.read(body, "$");
		assertThat(response).containsOnlyKeys("id", "name", "price", "status", "listedAt", "productDraftId");
		assertThat((String) JsonPath.read(body, "$.id")).isEqualTo(listed.productId().toString());
		assertThat((String) JsonPath.read(body, "$.name")).isEqualTo(f.name());
		assertThat((Integer) JsonPath.read(body, "$.price")).isEqualTo(3000);
		assertThat((String) JsonPath.read(body, "$.status")).isEqualTo("hidden");
		assertThat(Instant.parse(JsonPath.read(body, "$.listedAt"))).isEqualTo(instant(before.get("listedAt")));
		assertThat((String) JsonPath.read(body, "$.productDraftId")).isEqualTo(listed.draftId().toString());

		Map<String, Object> after = productRow(listed.productId());
		assertThat(after).containsEntry("status", "hidden");
		// 내용·진열 시각은 그대로이고 updatedAt만 바뀐다.
		for (String column : List.of("name", "price", "listedAt", "createdAt", "publishedProductRevisionId")) {
			assertThat(after.get(column)).as(column).isEqualTo(before.get(column));
		}
		assertThat(instant(after.get("updatedAt"))).isAfterOrEqualTo(instant(before.get("updatedAt")));
		assertThat(draftStatus(listed.draftId())).isEqualTo("approved");
	}

	@Test
	@DisplayName("ROC-178: 내리면 내린 시각 hiddenAt이 기록되고 updatedAt과 같은 시각이다. 진열 중에는 NULL이다")
	void recordsHiddenAt() throws Exception {
		Fixture f = fixture();
		Listed listed = listedProduct(f);
		assertThat(productRow(listed.productId()).get("hiddenAt")).isNull();

		hide(f.companyId(), listed.productId()).andExpect(status().isOk());

		Map<String, Object> after = productRow(listed.productId());
		assertThat(after.get("hiddenAt")).isNotNull();
		assertThat(instant(after.get("hiddenAt"))).isEqualTo(instant(after.get("updatedAt")))
			.isAfterOrEqualTo(instant(after.get("listedAt")));
	}

	@Test
	@DisplayName("ROC-178: 이미 내린 상품을 다시 내려도 hiddenAt은 처음 내린 시각 그대로다")
	void hideKeepsFirstHiddenAt() throws Exception {
		Fixture f = fixture();
		Listed listed = listedProduct(f);
		hide(f.companyId(), listed.productId()).andExpect(status().isOk());
		Object firstHiddenAt = productRow(listed.productId()).get("hiddenAt");

		hide(f.companyId(), listed.productId()).andExpect(status().isOk());

		assertThat(firstHiddenAt).isNotNull();
		assertThat(productRow(listed.productId()).get("hiddenAt")).isEqualTo(firstHiddenAt);
	}

	@Test
	@DisplayName("ROC-131: 이미 내린 상품을 다시 내려도 200이고 같은 응답이며 행은 바뀌지 않는다(멱등)")
	void hideIsIdempotent() throws Exception {
		Fixture f = fixture();
		Listed listed = listedProduct(f);
		String first = body(hide(f.companyId(), listed.productId()).andExpect(status().isOk()).andReturn());
		Map<String, Object> afterFirst = productRow(listed.productId());

		String second = body(hide(f.companyId(), listed.productId()).andExpect(status().isOk()).andReturn());

		assertThat(second).isEqualTo(first);
		assertThat(productRow(listed.productId())).isEqualTo(afterFirst);
	}

	// ===== 내린 뒤 공개 조회 =====

	@Test
	@DisplayName("ROC-131: 내린 상품은 장보기 목록(카테고리)·검색(keyword)에서 빠지고 상세는 404 PRODUCT_NOT_FOUND다")
	void hiddenProductLeavesShopping() throws Exception {
		Fixture f = fixture();
		Listed listed = listedProduct(f);
		assertThat(listIds("categoryId", String.valueOf(f.leafCategoryId()))).contains(listed.productId().toString());
		assertThat(listIds("keyword", f.keyword())).contains(listed.productId().toString());
		this.mvc.perform(asConsumer(get(PRODUCTS + "/" + listed.productId()))).andExpect(status().isOk());

		hide(f.companyId(), listed.productId()).andExpect(status().isOk());

		assertThat(listIds("categoryId", String.valueOf(f.leafCategoryId())))
			.doesNotContain(listed.productId().toString());
		assertThat(listIds("keyword", f.keyword())).doesNotContain(listed.productId().toString());
		assertError(this.mvc.perform(asConsumer(get(PRODUCTS + "/" + listed.productId()))).andReturn(), 404,
				ErrorCode.PRODUCT_NOT_FOUND);
	}

	// ===== 내린 뒤 행동 이벤트·주문 =====

	@Test
	@DisplayName("ROC-131: 내린 상품의 이벤트는 400 INVALID_EVENT(details.eventIds)이고 같은 묶음의 정상 이벤트도 저장하지 않는다")
	void rejectsEventsForHiddenProduct() throws Exception {
		Fixture f = fixture();
		Listed listed = listedProduct(f);
		UUID otherListed = insertExistingProduct(f.leafCategoryId());
		UUID consumerId = insertConsumer();
		hide(f.companyId(), listed.productId()).andExpect(status().isOk());
		Map<String, Object> valid = event(otherListed, "product_view");
		Map<String, Object> hiddenView = event(listed.productId(), "product_view");
		Map<String, Object> hiddenImpression = event(listed.productId(), "impression");

		MvcResult result = sendEvents(consumerId, hiddenView, valid, hiddenImpression).andReturn();

		assertError(result, 400, ErrorCode.INVALID_EVENT);
		List<String> eventIds = JsonPath.read(body(result), "$.error.details.eventIds");
		assertThat(eventIds).containsExactly(idOf(hiddenView), idOf(hiddenImpression));
		assertThat(countEvent(idOf(valid))).isZero();
		assertThat(countEvent(idOf(hiddenView))).isZero();
		assertThat(countEvent(idOf(hiddenImpression))).isZero();

		// 내린 상품을 뺀 나머지는 다시 보내면 저장된다.
		sendEvents(consumerId, valid).andExpect(status().isAccepted());
		assertThat(countEvent(idOf(valid))).isOne();
	}

	@Test
	@DisplayName("ROC-131: 내리기 전에 저장된 행동 이벤트·가상 주문·구매 이벤트는 내린 뒤에도 지워지거나 바뀌지 않는다")
	void keepsEventsAndOrdersCollectedBeforeHide() throws Exception {
		Fixture f = fixture();
		Listed listed = listedProduct(f);
		UUID consumerId = insertConsumer();
		Map<String, Object> view = event(listed.productId(), "product_view");
		sendEvents(consumerId, view).andExpect(status().isAccepted());
		MvcResult ordered = order(consumerId, listed.productId()).andExpect(status().isCreated()).andReturn();
		UUID orderId = UUID.fromString(JsonPath.read(body(ordered), "$.id"));
		List<Map<String, Object>> eventsBefore = eventsOfProduct(listed.productId());
		Map<String, Object> orderBefore = orderRow(orderId);
		List<Map<String, Object>> itemsBefore = orderItems(orderId);
		assertThat(eventsBefore).hasSize(2);

		hide(f.companyId(), listed.productId()).andExpect(status().isOk());

		assertThat(eventsOfProduct(listed.productId())).isEqualTo(eventsBefore);
		assertThat(orderRow(orderId)).isEqualTo(orderBefore);
		assertThat(orderItems(orderId)).isEqualTo(itemsBefore);
	}

	@Test
	@DisplayName("ROC-131: 내리기 전에 저장된 이벤트를 내린 뒤 같은 id로 다시 보내면 202 duplicates이고 행은 늘지 않는다(공통 ADR-026 결정 1)")
	void resentEventAfterHideIsDuplicate() throws Exception {
		Fixture f = fixture();
		Listed listed = listedProduct(f);
		UUID consumerId = insertConsumer();
		Map<String, Object> view = event(listed.productId(), "product_view");
		sendEvents(consumerId, view).andExpect(status().isAccepted());
		List<Map<String, Object>> before = eventsOfProduct(listed.productId());
		int totalBefore = countAllEvents();
		hide(f.companyId(), listed.productId()).andExpect(status().isOk());

		// 이미 저장된 id는 상품 확인보다 중복 판정이 먼저라, 내린 상품을 가리켜도 중복으로 받는다.
		MvcResult result = sendEvents(consumerId, view).andExpect(status().isAccepted()).andReturn();

		List<String> saved = JsonPath.read(body(result), "$.saved");
		List<String> duplicates = JsonPath.read(body(result), "$.duplicates");
		assertThat(saved).isEmpty();
		assertThat(duplicates).containsExactly(idOf(view));
		assertThat(countEvent(idOf(view))).isOne();
		assertThat(eventsOfProduct(listed.productId())).isEqualTo(before);
		assertThat(countAllEvents()).isEqualTo(totalBefore);
	}

	@Test
	@DisplayName("ROC-131: 내린 상품의 저장된 이벤트와 진열 상품의 새 이벤트를 함께 보내면 202이고 새 것만 saved, 저장된 것은 반복 횟수만큼 duplicates(요청 순서)다")
	void resentEventAfterHideWithNewListedEvent() throws Exception {
		Fixture f = fixture();
		Listed listed = listedProduct(f);
		UUID otherListed = insertExistingProduct(f.leafCategoryId());
		UUID consumerId = insertConsumer();
		Map<String, Object> view = event(listed.productId(), "product_view");
		sendEvents(consumerId, view).andExpect(status().isAccepted());
		hide(f.companyId(), listed.productId()).andExpect(status().isOk());
		Map<String, Object> fresh = event(otherListed, "product_view");

		MvcResult result = sendEvents(consumerId, view, fresh, fresh, view).andExpect(status().isAccepted())
			.andReturn();

		List<String> saved = JsonPath.read(body(result), "$.saved");
		List<String> duplicates = JsonPath.read(body(result), "$.duplicates");
		assertThat(saved).containsExactly(idOf(fresh));
		assertThat(duplicates).containsExactly(idOf(view), idOf(fresh), idOf(view));
		assertThat(countEvent(idOf(view))).isOne();
		assertThat(countEvent(idOf(fresh))).isOne();
	}

	@Test
	@DisplayName("ROC-131: 내린 상품의 저장된 이벤트와 새 이벤트가 섞이면 400 INVALID_EVENT이고 details.eventIds에는 새 id만 담기며 아무것도 저장하지 않는다")
	void rejectsOnlyNewEventsForHiddenProduct() throws Exception {
		Fixture f = fixture();
		Listed listed = listedProduct(f);
		UUID consumerId = insertConsumer();
		Map<String, Object> view = event(listed.productId(), "product_view");
		sendEvents(consumerId, view).andExpect(status().isAccepted());
		List<Map<String, Object>> before = eventsOfProduct(listed.productId());
		int totalBefore = countAllEvents();
		hide(f.companyId(), listed.productId()).andExpect(status().isOk());
		Map<String, Object> newImpression = event(listed.productId(), "impression");

		MvcResult result = sendEvents(consumerId, view, newImpression).andReturn();

		assertError(result, 400, ErrorCode.INVALID_EVENT);
		List<String> eventIds = JsonPath.read(body(result), "$.error.details.eventIds");
		assertThat(eventIds).containsExactly(idOf(newImpression));
		assertThat(countEvent(idOf(newImpression))).isZero();
		assertThat(eventsOfProduct(listed.productId())).isEqualTo(before);
		assertThat(countAllEvents()).isEqualTo(totalBefore);
	}

	@Test
	@DisplayName("ROC-131: 내린 상품을 주문하면 400 PRODUCT_NOT_LISTED이고 주문이 생기지 않는다")
	void rejectsOrderForHiddenProduct() throws Exception {
		Fixture f = fixture();
		Listed listed = listedProduct(f);
		UUID consumerId = insertConsumer();
		hide(f.companyId(), listed.productId()).andExpect(status().isOk());

		assertError(order(consumerId, listed.productId()).andReturn(), 400, ErrorCode.PRODUCT_NOT_LISTED);

		assertThat(this.jdbc.queryForObject("select count(*) from \"virtualOrder\" where \"consumerId\" = ?",
				Integer.class, consumerId))
			.isZero();
	}

	@Test
	@DisplayName("ROC-131: 내린 상품의 등록 건은 approved로 남아 수정본 저장·진열 요청 모두 409 PRODUCT_LISTED다(재진열 없음)")
	void hiddenProductDraftStaysLocked() throws Exception {
		Fixture f = fixture();
		Listed listed = listedProduct(f);
		hide(f.companyId(), listed.productId()).andExpect(status().isOk());

		assertError(this.mvc
			.perform(as(post(DRAFTS + "/" + listed.draftId() + "/revisions"), f.companyId(), AccountRole.COMPANY)
				.contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(revisionBody(f))))
			.andReturn(), 409, ErrorCode.PRODUCT_LISTED);
		assertError(this.mvc
			.perform(as(post(DRAFTS + "/" + listed.draftId() + "/submit"), f.companyId(), AccountRole.COMPANY)
				.header(IdempotencyService.HEADER, "submit-" + UUID.randomUUID()))
			.andReturn(), 409, ErrorCode.PRODUCT_LISTED);

		assertThat(draftStatus(listed.draftId())).isEqualTo("approved");
		assertThat(productRow(listed.productId())).containsEntry("status", "hidden");
	}

	// ===== 오류 =====

	@Test
	@DisplayName("ROC-131: 없는 상품이면 404 PRODUCT_NOT_FOUND다(status가 틀려도 404가 먼저)")
	void unknownProductIsNotFound() throws Exception {
		Fixture f = fixture();

		assertError(hide(f.companyId(), UUID.randomUUID()).andReturn(), 404, ErrorCode.PRODUCT_NOT_FOUND);
		assertError(patchAs(f.companyId(), AccountRole.COMPANY, UUID.randomUUID(), "{\"status\":\"foo\"}").andReturn(),
				404, ErrorCode.PRODUCT_NOT_FOUND);
	}

	@Test
	@DisplayName("ROC-131: 다른 기업의 상품이면 403 FORBIDDEN_COMPANY이고 응답에 그 상품 정보가 없으며 행이 바뀌지 않는다")
	void otherCompanyIsForbidden() throws Exception {
		Fixture owner = fixture();
		Listed listed = listedProduct(owner);
		Fixture other = fixture();
		Map<String, Object> before = productRow(listed.productId());

		MvcResult result = hide(other.companyId(), listed.productId()).andReturn();

		assertError(result, 403, ErrorCode.FORBIDDEN_COMPANY);
		assertThat(body(result)).doesNotContain(listed.draftId().toString()).doesNotContain(owner.name());
		assertThat(productRow(listed.productId())).isEqualTo(before);
	}

	@Test
	@DisplayName("ROC-131: 기업과 연결되지 않은 기존 상품(existing, companyId NULL)은 403 FORBIDDEN_COMPANY이고 행이 바뀌지 않는다")
	void existingProductIsForbidden() throws Exception {
		Fixture f = fixture();
		UUID existing = insertExistingProduct(f.leafCategoryId());
		Map<String, Object> before = productRow(existing);

		assertError(hide(f.companyId(), existing).andReturn(), 403, ErrorCode.FORBIDDEN_COMPANY);

		assertThat(productRow(existing)).isEqualTo(before).containsEntry("status", "listed");
	}

	@ParameterizedTest(name = "[{index}] {0}")
	@ValueSource(strings = { "{\"status\":\"listed\"}", "{\"status\":\"foo\"}", "{}", "{\"status\":null}",
			"{\"status\":\"\"}", "{\"status\":\"HIDDEN\"}", "{\"status\":1}", "{\"status\":[\"hidden\"]}",
			"[\"hidden\"]", "\"hidden\"", "null" })
	@DisplayName("ROC-131: status가 hidden이 아니거나 없으면 400 INVALID_STATUS이고 행이 바뀌지 않는다")
	void rejectsInvalidStatus(String requestBody) throws Exception {
		Fixture f = fixture();
		Listed listed = listedProduct(f);
		Map<String, Object> before = productRow(listed.productId());

		assertError(patchAs(f.companyId(), AccountRole.COMPANY, listed.productId(), requestBody).andReturn(), 400,
				INVALID_STATUS);

		assertThat(productRow(listed.productId())).isEqualTo(before).containsEntry("status", "listed");
	}

	@Test
	@DisplayName("ROC-131: 빈 본문이면(Content-Type이 application/json이거나 없을 때) 400 INVALID_STATUS다")
	void rejectsMissingBody() throws Exception {
		Fixture f = fixture();
		Listed listed = listedProduct(f);

		assertError(this.mvc
			.perform(as(patch(path(listed.productId())), f.companyId(), AccountRole.COMPANY)
				.contentType(MediaType.APPLICATION_JSON))
			.andReturn(), 400, INVALID_STATUS);
		assertError(this.mvc.perform(as(patch(path(listed.productId())), f.companyId(), AccountRole.COMPANY))
			.andReturn(), 400, INVALID_STATUS);

		assertThat(productRow(listed.productId())).containsEntry("status", "listed");
	}

	@Test
	@DisplayName("ROC-131: 본문이 있는데 Content-Type이 없거나 text/plain이면 컨트롤러 전에 415 UNSUPPORTED_MEDIA_TYPE이다(소유 확인보다 먼저)")
	void rejectsNonJsonContentTypeBeforeOwnership() throws Exception {
		Fixture owner = fixture();
		Listed listed = listedProduct(owner);
		Fixture other = fixture();

		assertError(this.mvc
			.perform(as(patch(path(listed.productId())), owner.companyId(), AccountRole.COMPANY).content(HIDDEN_BODY))
			.andReturn(), 415, ErrorCode.UNSUPPORTED_MEDIA_TYPE);
		assertError(this.mvc
			.perform(as(patch(path(listed.productId())), owner.companyId(), AccountRole.COMPANY)
				.contentType(MediaType.TEXT_PLAIN)
				.content(HIDDEN_BODY))
			.andReturn(), 415, ErrorCode.UNSUPPORTED_MEDIA_TYPE);
		// 다른 기업의 상품·없는 상품이어도 403·404보다 415가 먼저다.
		assertError(this.mvc
			.perform(as(patch(path(listed.productId())), other.companyId(), AccountRole.COMPANY)
				.contentType(MediaType.TEXT_PLAIN)
				.content(HIDDEN_BODY))
			.andReturn(), 415, ErrorCode.UNSUPPORTED_MEDIA_TYPE);
		assertError(this.mvc
			.perform(as(patch(path(UUID.randomUUID())), owner.companyId(), AccountRole.COMPANY)
				.contentType(MediaType.TEXT_PLAIN)
				.content(HIDDEN_BODY))
			.andReturn(), 415, ErrorCode.UNSUPPORTED_MEDIA_TYPE);

		assertThat(productRow(listed.productId())).containsEntry("status", "listed");
	}

	@Test
	@DisplayName("ROC-131: 내린 상품을 listed로 바꾸려 하면 400 INVALID_STATUS이고 hidden 그대로다(재진열 없음)")
	void cannotRelistHiddenProduct() throws Exception {
		Fixture f = fixture();
		Listed listed = listedProduct(f);
		hide(f.companyId(), listed.productId()).andExpect(status().isOk());

		assertError(
				patchAs(f.companyId(), AccountRole.COMPANY, listed.productId(), "{\"status\":\"listed\"}").andReturn(),
				400, INVALID_STATUS);

		assertThat(productRow(listed.productId())).containsEntry("status", "hidden");
	}

	@Test
	@DisplayName("ROC-131: 다른 기업의 상품에 잘못된 status를 보내도 소유 확인이 먼저라 403 FORBIDDEN_COMPANY다")
	void ownershipComesBeforeStatusValidation() throws Exception {
		Fixture owner = fixture();
		Listed listed = listedProduct(owner);
		Fixture other = fixture();
		UUID existing = insertExistingProduct(owner.leafCategoryId());

		assertError(patchAs(other.companyId(), AccountRole.COMPANY, listed.productId(), "{\"status\":\"foo\"}")
			.andReturn(), 403, ErrorCode.FORBIDDEN_COMPANY);
		assertError(this.mvc
			.perform(as(patch(path(listed.productId())), other.companyId(), AccountRole.COMPANY)
				.contentType(MediaType.APPLICATION_JSON))
			.andReturn(), 403, ErrorCode.FORBIDDEN_COMPANY);
		assertError(patchAs(owner.companyId(), AccountRole.COMPANY, existing, "{}").andReturn(), 403,
				ErrorCode.FORBIDDEN_COMPANY);

		assertThat(productRow(listed.productId())).containsEntry("status", "listed");
	}

	@Test
	@DisplayName("ROC-131: 본문이 JSON이 아니면 공통 400 INVALID_INPUT이다")
	void rejectsMalformedJson() throws Exception {
		Fixture f = fixture();
		Listed listed = listedProduct(f);

		assertError(patchAs(f.companyId(), AccountRole.COMPANY, listed.productId(), "{\"status\": hidden").andReturn(),
				400, ErrorCode.INVALID_INPUT);

		assertThat(productRow(listed.productId())).containsEntry("status", "listed");
	}

	@Test
	@DisplayName("ROC-131: 소비자·운영자는 403 FORBIDDEN, 토큰이 없으면 401 UNAUTHORIZED이고 행이 바뀌지 않는다")
	void otherRolesAreRejected() throws Exception {
		Fixture f = fixture();
		Listed listed = listedProduct(f);

		assertError(patchAs(UUID.randomUUID(), AccountRole.CONSUMER, listed.productId(), HIDDEN_BODY).andReturn(), 403,
				ErrorCode.FORBIDDEN);
		assertError(patchAs(UUID.randomUUID(), AccountRole.OPERATOR, listed.productId(), HIDDEN_BODY).andReturn(), 403,
				ErrorCode.FORBIDDEN);
		assertError(this.mvc
			.perform(patch(path(listed.productId())).contentType(MediaType.APPLICATION_JSON).content(HIDDEN_BODY))
			.andReturn(), 401, ErrorCode.UNAUTHORIZED);

		assertThat(productRow(listed.productId())).containsEntry("status", "listed");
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
				""", UUID.class, companyId, "product-images/" + UUID.randomUUID() + ".png");
		String token = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		return new Fixture(companyId, leaf, imageId, "내릴 그래놀라바 " + token, "Kw" + token + "Zq");
	}

	private int insertCategory(int depth, Integer parentId) {
		return this.jdbc.queryForObject("""
				insert into category (depth, "parentCategoryId", name, "naverCategoryCode") values (?, ?, ?, 'T-' || gen_random_uuid()) returning id
				""", Integer.class, depth, parentId, "카테고리-" + UUID.randomUUID());
	}

	/** 승인돼 진열된 테스트 상품: 등록 건(approved)·수정본·진열 상품(listed)을 서로 잇는다. */
	private Listed listedProduct(Fixture f) {
		UUID draftId = this.jdbc.queryForObject("""
				insert into "productDraft" ("companyId", "entryPath") values (?, 'direct') returning id
				""", UUID.class, f.companyId());
		UUID revisionId = this.jdbc.queryForObject("""
				insert into "productRevision"
				  ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel", "keyFeatures",
				   keywords, description, "mainProductImageId")
				values (?, 1, ?, ?, 3000, '120g', '간편 조리', array[?], '기업이 쓴 상품 설명', ?) returning id
				""", UUID.class, draftId, f.name(), f.leafCategoryId(), f.keyword(), f.imageId());
		UUID productId = this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", "companyId", name, price, "unitLabel", description,
				  keywords, "mainProductImageId", "publishedProductRevisionId")
				values ('upcoming', ?, ?, ?, 3000, '120g', '기업이 쓴 상품 설명', array[?], ?, ?) returning id
				""", UUID.class, f.leafCategoryId(), f.companyId(), f.name(), f.keyword(), f.imageId(), revisionId);
		this.jdbc.update("""
				update "productDraft" set status = 'approved', "latestProductRevisionId" = ?, "productId" = ?
				where id = ?
				""", revisionId, productId, draftId);
		return new Listed(draftId, productId);
	}

	/** 기업과 연결되지 않은 기존 상품(existing, companyId NULL). */
	private UUID insertExistingProduct(int categoryId) {
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1) returning id
				""", UUID.class, "product-images/" + UUID.randomUUID() + ".png");
		return this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", name, price, "unitLabel", description, "mainProductImageId")
				values ('existing', ?, '기존 상품', 4500, '1개', '설명', ?) returning id
				""", UUID.class, categoryId, imageId);
	}

	private UUID insertConsumer() {
		return this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender, status) values (?, '20대', '여', 'active') returning id
				""", UUID.class, "소비자" + UUID.randomUUID().toString().substring(0, 8));
	}

	private static Map<String, Object> revisionBody(Fixture f) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("name", "내린 뒤 바꾼 이름");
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

	private static Map<String, Object> event(UUID productId, String eventType) {
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("id", UUID.randomUUID().toString());
		event.put("eventType", eventType);
		event.put("productId", productId.toString());
		event.put("presentedPrice", 3000);
		event.put("occurredAt", "2026-11-02T01:00:00Z");
		return event;
	}

	private static String idOf(Map<String, Object> event) {
		return (String) event.get("id");
	}

	private static String path(UUID productId) {
		return COMPANY_PRODUCTS + "/" + productId;
	}

	private ResultActions hide(UUID companyId, UUID productId) throws Exception {
		return patchAs(companyId, AccountRole.COMPANY, productId, HIDDEN_BODY);
	}

	private ResultActions patchAs(UUID accountId, AccountRole role, UUID productId, String requestBody)
			throws Exception {
		return this.mvc.perform(as(patch(path(productId)), accountId, role).contentType(MediaType.APPLICATION_JSON)
			.content(requestBody));
	}

	@SafeVarargs
	private ResultActions sendEvents(UUID consumerId, Map<String, Object>... events) throws Exception {
		return this.mvc.perform(as(post(EVENTS), consumerId, AccountRole.CONSUMER)
			.contentType(MediaType.APPLICATION_JSON)
			.content(JSON.writeValueAsString(Map.of("events", List.of(events)))));
	}

	// 가상 주문은 Idempotency-Key가 필수다(ROC-126). 요청마다 새 키를 붙인다.
	private ResultActions order(UUID consumerId, UUID productId) throws Exception {
		return this.mvc.perform(as(post(VIRTUAL_ORDERS), consumerId, AccountRole.CONSUMER)
			.header(IdempotencyService.HEADER, "order-" + UUID.randomUUID())
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"purchasePath":"direct","items":[{"productId":"%s","quantity":1}]}""".formatted(productId)));
	}

	private List<String> listIds(String param, String value) throws Exception {
		List<String> ids = new ArrayList<>();
		String cursor = null;
		do {
			MockHttpServletRequestBuilder request = get(PRODUCTS).param(param, value).param("size", "100");
			if (cursor != null) {
				request.param("cursor", cursor);
			}
			String body = body(this.mvc.perform(asConsumer(request)).andExpect(status().isOk()).andReturn());
			ids.addAll(JsonPath.read(body, "$.items[*].id"));
			cursor = JsonPath.read(body, "$.nextCursor");
		}
		while (cursor != null);
		return ids;
	}

	private MockHttpServletRequestBuilder asConsumer(MockHttpServletRequestBuilder request) {
		return as(request, UUID.randomUUID(), AccountRole.CONSUMER);
	}

	private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, UUID accountId,
			AccountRole role) {
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.tokens.issueAccessToken(accountId, role));
	}

	private Map<String, Object> productRow(UUID productId) {
		return this.jdbc.queryForMap("""
				select "productType", "categoryId", "companyId", name, price, "unitLabel", description,
				       keywords::text as keywords, "mainProductImageId", "publishedProductRevisionId", status,
				       "listedAt", "createdAt", "updatedAt", "hiddenAt"
				from product where id = ?
				""", productId);
	}

	private String draftStatus(UUID draftId) {
		return this.jdbc.queryForObject("select status from \"productDraft\" where id = ?", String.class, draftId);
	}

	private int countEvent(String eventId) {
		return this.jdbc.queryForObject("select count(*) from \"behaviorEvent\" where id = ?", Integer.class,
				UUID.fromString(eventId));
	}

	private int countAllEvents() {
		return this.jdbc.queryForObject("select count(*) from \"behaviorEvent\"", Integer.class);
	}

	private List<Map<String, Object>> eventsOfProduct(UUID productId) {
		return this.jdbc.queryForList("select * from \"behaviorEvent\" where \"productId\" = ? order by id",
				productId);
	}

	private Map<String, Object> orderRow(UUID orderId) {
		return this.jdbc.queryForMap("select * from \"virtualOrder\" where id = ?", orderId);
	}

	private List<Map<String, Object>> orderItems(UUID orderId) {
		return this.jdbc.queryForList("""
				select * from "virtualOrderItem" where "virtualOrderId" = ? order by "productId"
				""", orderId);
	}

	private static Instant instant(Object timestamp) {
		if (timestamp instanceof OffsetDateTime offset) {
			return offset.toInstant();
		}
		return ((Timestamp) timestamp).toInstant();
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	private static void assertError(MvcResult result, int status, ErrorCode code) throws Exception {
		assertError(result, status, code.name());
	}

	private static void assertError(MvcResult result, int status, String code) throws Exception {
		assertThat(result.getResponse().getStatus()).isEqualTo(status);
		String requestId = result.getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(requestId).startsWith("req_");
		String body = body(result);
		assertThat((String) JsonPath.read(body, "$.error.code")).isEqualTo(code);
		assertThat((String) JsonPath.read(body, "$.error.message")).isEqualTo(ErrorCode.valueOf(code).message());
		assertThat((String) JsonPath.read(body, "$.error.requestId")).isEqualTo(requestId);
	}

	private record Fixture(UUID companyId, int leafCategoryId, UUID imageId, String name, String keyword) {
	}

	private record Listed(UUID draftId, UUID productId) {
	}

}
