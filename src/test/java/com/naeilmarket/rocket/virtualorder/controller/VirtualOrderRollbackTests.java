package com.naeilmarket.rocket.virtualorder.controller;

import java.util.UUID;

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

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.virtualorder.persistence.VirtualOrderStore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 주문 행을 넣은 뒤 항목 저장이 실패하면 주문 전체가 롤백되는지 확인한다.
 * 저장소를 스파이로 바꾸므로 다른 가상 주문 테스트와 컨텍스트를 나눈다.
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
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"purchasePath":"direct","items":[{"productId":"%s","quantity":1}]}""".formatted(productId)))
			.andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.error.code").value("INTERNAL_ERROR"));

		// 주문 행은 실제로 넣은 뒤에 실패했다.
		verify(this.store).insertOrder(anyString(), eq(consumerId), eq("direct"), eq(1_200), isNull(), any());
		assertThat(this.jdbc.queryForObject("select count(*) from \"virtualOrder\" where \"consumerId\" = ?",
				Integer.class, consumerId))
			.isZero();
		assertThat(this.jdbc.queryForObject("select count(*) from \"virtualOrderItem\" where \"productId\" = ?",
				Integer.class, productId))
			.isZero();
	}

	private UUID insertListedProduct() {
		int categoryId = this.jdbc.queryForObject("insert into category (depth, name) values (1, ?) returning id",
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
