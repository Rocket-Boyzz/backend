package com.naeilmarket.rocket.virtualorder.persistence;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.virtualorder.persistence.VirtualOrderStore.ListedProduct;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 가상 주문 저장소의 상품 조회를 PostgreSQL 17(Testcontainers)에서 확인한다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class VirtualOrderStoreTests {

	// PostgreSQL 확장 프로토콜의 바인드 변수 한도(65,535개)를 넘는 개수
	private static final int BEYOND_BIND_LIMIT = 70_000;

	@Autowired
	private VirtualOrderStore store;

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	@DisplayName("ROC-112 개선: 진열 중인 상품만 돌려주고 내린 상품·없는 상품은 뺀다")
	void findsOnlyListedProducts() {
		int categoryId = insertCategory();
		UUID listed = insertProduct(categoryId, "보리차", 1_200, "listed");
		UUID hidden = insertProduct(categoryId, "옥수수차", 1_500, "hidden");

		List<ListedProduct> found = this.store.findListedProducts(List.of(listed, hidden, UUID.randomUUID()));

		assertThat(found).containsExactly(new ListedProduct(listed, "보리차", 1_200, categoryId));
	}

	@Test
	@DisplayName("ROC-112 개선: ID 목록이 바인드 변수 한도(65,535개)를 넘어도 배열 하나로 넘겨 조회한다")
	void findsListedProductsBeyondBindLimit() {
		int categoryId = insertCategory();
		UUID listed = insertProduct(categoryId, "보리차", 1_200, "listed");
		List<UUID> productIds = new ArrayList<>(BEYOND_BIND_LIMIT);
		productIds.add(listed);
		while (productIds.size() < BEYOND_BIND_LIMIT) {
			productIds.add(UUID.randomUUID());
		}

		List<ListedProduct> found = this.store.findListedProducts(productIds);

		assertThat(found).extracting(ListedProduct::id).containsExactly(listed);
	}

	/** 대분류(depth 1) 카테고리를 새로 넣는다. */
	private int insertCategory() {
		return this.jdbc.queryForObject("insert into category (depth, name, \"naverCategoryCode\") values (1, ?, 'T-' || gen_random_uuid()) returning id",
				Integer.class, "카테고리-" + UUID.randomUUID());
	}

	/** 기존 상품(existing, 기업 없음) 한 행을 넣는다. */
	private UUID insertProduct(int categoryId, String name, int price, String status) {
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1) returning id""", UUID.class,
				"test/" + UUID.randomUUID() + ".png");
		return this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", name, price, "unitLabel", description,
				  "mainProductImageId", status, "hiddenAt")
				values ('existing', ?, ?, ?, '1개', '상품 설명', ?, ?, case when cast(? as text) = 'hidden' then now() end)
				returning id""", UUID.class, categoryId, name, price, imageId, status, status);
	}

}
