package com.naeilmarket.rocket.virtualorder.controller;

import java.util.List;
import java.util.UUID;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.event.persistence.BehaviorEventRecordResult;
import com.naeilmarket.rocket.event.persistence.BehaviorEventRecorder;
import com.naeilmarket.rocket.virtualorder.persistence.VirtualOrderStore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 주문 행을 넣은 뒤 항목 저장이나 구매 이벤트 저장이 실패하면 주문·항목·이벤트가 모두 롤백되는지 확인한다.
 * 저장소와 이벤트 저장기를 스파이로 바꾸므로 다른 가상 주문 테스트와 컨텍스트를 나눈다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class VirtualOrderRollbackTests {

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@MockitoSpyBean
	private VirtualOrderStore store;

	@MockitoSpyBean
	private BehaviorEventRecorder eventRecorder;

	@Test
	@DisplayName("항목 저장이 실패하면 500 INTERNAL_ERROR이고 이미 넣은 virtualOrder 행도 남지 않는다")
	void rollsBackOrderWhenItemInsertFails() throws Exception {
		UUID consumerId = this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender) values (?, '40대', '여') returning id""",
				UUID.class, "소비자-" + UUID.randomUUID());
		UUID productId = insertListedProduct();
		doThrow(new IllegalStateException("item insert failed")).when(this.store).insertItems(any(), any());

		this.mvc
			.perform(post("/api/v1/virtual-orders")
				.header(HttpHeaders.AUTHORIZATION,
						"Bearer " + this.tokens.issueAccessToken(consumerId, AccountRole.CONSUMER))
				.header(IdempotencyService.HEADER, "order-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"purchasePath":"direct","items":[{"productId":"%s","quantity":1}]}""".formatted(productId)))
			.andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.error.code").value("INTERNAL_ERROR"));

		// 주문 행은 실제로 넣은 뒤에 실패했다.
		verify(this.store).insertOrder(anyString(), eq(consumerId), eq("direct"), eq(1_200L), isNull(), any());
		assertThat(this.jdbc.queryForObject("select count(*) from \"virtualOrder\" where \"consumerId\" = ?",
				Integer.class, consumerId))
			.isZero();
		assertThat(this.jdbc.queryForObject("select count(*) from \"virtualOrderItem\" where \"productId\" = ?",
				Integer.class, productId))
			.isZero();
		assertThat(countIdempotencyRecords(consumerId)).isZero();
	}

	@Test
	@DisplayName("ROC-117: 구매 이벤트를 넣은 뒤 실패하면 500이고 주문·항목·이벤트가 모두 남지 않는다")
	void rollsBackOrderWhenPurchaseEventFails() throws Exception {
		UUID consumerId = insertConsumer();
		UUID productId = insertListedProduct();
		AtomicInteger eventsInsertedBeforeFailure = new AtomicInteger();
		doAnswer((invocation) -> {
			invocation.callRealMethod();
			eventsInsertedBeforeFailure.set(countEvents(consumerId));
			throw new IllegalStateException("event insert failed");
		}).when(this.eventRecorder).record(any(), any());

		placeOrder(consumerId, productId).andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.error.code").value("INTERNAL_ERROR"));

		// 이벤트는 실제로 넣은 뒤에 실패했다.
		assertThat(eventsInsertedBeforeFailure).hasValue(1);
		assertNothingSaved(consumerId, productId);
	}

	@Test
	@DisplayName("ROC-117: 서버가 만든 이벤트 id가 이미 있어 duplicates로 나오면 500이고 주문·항목·이벤트를 남기지 않는다")
	void rollsBackOrderWhenPurchaseEventIsReportedDuplicate() throws Exception {
		UUID consumerId = insertConsumer();
		UUID productId = insertListedProduct();
		doReturn(new BehaviorEventRecordResult(List.of(), List.of(UUID.randomUUID()))).when(this.eventRecorder)
			.record(any(), any());

		placeOrder(consumerId, productId).andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.error.code").value("INTERNAL_ERROR"));

		assertNothingSaved(consumerId, productId);
	}

	private ResultActions placeOrder(UUID consumerId, UUID productId)
			throws Exception {
		return this.mvc.perform(post("/api/v1/virtual-orders")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.tokens.issueAccessToken(consumerId, AccountRole.CONSUMER))
			.header(IdempotencyService.HEADER, "order-" + UUID.randomUUID())
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"purchasePath":"direct","items":[{"productId":"%s","quantity":1}]}""".formatted(productId)));
	}

	private void assertNothingSaved(UUID consumerId, UUID productId) {
		assertThat(this.jdbc.queryForObject("select count(*) from \"virtualOrder\" where \"consumerId\" = ?",
				Integer.class, consumerId))
			.isZero();
		assertThat(this.jdbc.queryForObject("select count(*) from \"virtualOrderItem\" where \"productId\" = ?",
				Integer.class, productId))
			.isZero();
		assertThat(countEvents(consumerId)).isZero();
		// ROC-126: 주문이 롤백되면 같은 트랜잭션의 멱등 기록도 남지 않는다.
		assertThat(countIdempotencyRecords(consumerId)).isZero();
	}

	private int countIdempotencyRecords(UUID consumerId) {
		return this.jdbc.queryForObject("select count(*) from \"idempotencyRecord\" where \"accountId\" = ?",
				Integer.class, consumerId);
	}

	private int countEvents(UUID consumerId) {
		return this.jdbc.queryForObject("select count(*) from \"behaviorEvent\" where \"consumerId\" = ?",
				Integer.class, consumerId);
	}

	private UUID insertConsumer() {
		return this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender) values (?, '40대', '여') returning id""",
				UUID.class, "소비자-" + UUID.randomUUID());
	}

	private UUID insertListedProduct() {
		int categoryId = this.jdbc.queryForObject("insert into category (depth, name, \"naverCategoryCode\") values (1, ?, 'T-' || gen_random_uuid()) returning id",
				Integer.class, "카테고리-" + UUID.randomUUID());
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1) returning id""", UUID.class,
				"test/" + UUID.randomUUID() + ".png");
		return this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", name, price, "unitLabel", description,
				  "mainProductImageId")
				values ('existing', ?, '보리차', 1200, '1개', '상품 설명', ?) returning id""", UUID.class, categoryId,
				imageId);
	}

}
