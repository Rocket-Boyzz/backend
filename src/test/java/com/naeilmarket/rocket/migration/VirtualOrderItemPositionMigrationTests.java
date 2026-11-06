package com.naeilmarket.rocket.migration;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V5(가상 주문 항목 순서 "position", ROC-128)가 이미 저장된 항목에 순서를 채우는지 확인한다.
 * 공용 스키마(public)는 테스트 시작 때 최신까지 적용돼 있으므로, 별도 스키마에 V4까지만 적용하고 position 없는 항목을 넣은 뒤
 * 나머지 마이그레이션을 적용한다(AgeGroupMigrationTests와 같은 방법).
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class VirtualOrderItemPositionMigrationTests {

	private static final String SCHEMA = "order_item_position_v5_test";

	@Autowired
	private DataSource dataSource;

	@Autowired
	private JdbcTemplate jdbc;

	@BeforeEach
	void migrateUpToV4() {
		dropSchema();
		flyway().target("4").load().migrate();
	}

	@AfterEach
	void dropSchema() {
		this.jdbc.execute("drop schema if exists " + SCHEMA + " cascade");
	}

	@Test
	@DisplayName("ROC-128: V5는 기존 항목의 position을 주문마다 productName, productId 순서로 0부터 채운다")
	void fillsExistingPositionsByNameThenProductId() {
		UUID consumerId = insertConsumer();
		int categoryId = insertCategory();
		UUID cider = insertProduct(categoryId);
		UUID apple = insertProduct(categoryId);
		UUID sameNameLow = insertProduct(categoryId);
		UUID sameNameHigh = insertProduct(categoryId);
		// PostgreSQL의 uuid 순서는 바이트 순이라 소문자 표준 문자열 순서와 같다. UUID.compareTo(부호 있는 long 비교)는 다르다.
		if (sameNameLow.toString().compareTo(sameNameHigh.toString()) > 0) {
			UUID swap = sameNameLow;
			sameNameLow = sameNameHigh;
			sameNameHigh = swap;
		}
		UUID first = insertOrder(consumerId);
		insertItem(first, cider, "다 사이다");
		insertItem(first, sameNameHigh, "나 보리차");
		insertItem(first, apple, "가 사과");
		insertItem(first, sameNameLow, "나 보리차");
		UUID second = insertOrder(consumerId);
		insertItem(second, cider, "다 사이다");

		flyway().load().migrate();

		assertThat(positions(first)).containsExactly(Map.entry(apple, 0), Map.entry(sameNameLow, 1),
				Map.entry(sameNameHigh, 2), Map.entry(cider, 3));
		assertThat(positions(second)).containsExactly(Map.entry(cider, 0));
	}

	@Test
	@DisplayName("ROC-128: V5 뒤에는 position이 필수이고 같은 주문 안에서 겹칠 수 없으며 0 이상이다")
	void positionIsRequiredUniqueAndNonNegative() {
		flyway().load().migrate();
		UUID consumerId = insertConsumer();
		int categoryId = insertCategory();
		UUID orderId = insertOrder(consumerId);
		UUID first = insertProduct(categoryId);
		UUID second = insertProduct(categoryId);
		UUID third = insertProduct(categoryId);
		insertItem(orderId, first, "가", 0);

		assertThatThrownBy(() -> insertItem(orderId, second, "나")).isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("position");
		assertThatThrownBy(() -> insertItem(orderId, second, "나", 0))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("virtualOrderItem_virtualOrderId_position_key");
		assertThatThrownBy(() -> insertItem(orderId, third, "다", -1))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("virtualOrderItem_position_check");
		// 다른 주문은 같은 position을 쓸 수 있다.
		insertItem(insertOrder(consumerId), first, "가", 0);
	}

	private FluentConfiguration flyway() {
		return Flyway.configure().dataSource(this.dataSource).schemas(SCHEMA).locations("classpath:db/migration");
	}

	/** 주문의 항목을 position 순서로 (상품 ID → position). */
	private Map<UUID, Integer> positions(UUID orderId) {
		return this.jdbc.query("""
				select "productId", "position" from %s."virtualOrderItem" where "virtualOrderId" = ? order by "position"
				""".formatted(SCHEMA), (rs) -> {
			Map<UUID, Integer> rows = new LinkedHashMap<>();
			while (rs.next()) {
				rows.put(rs.getObject("productId", UUID.class), rs.getInt("position"));
			}
			return rows;
		}, orderId);
	}

	private UUID insertConsumer() {
		return this.jdbc.queryForObject("""
				insert into %s.consumer (nickname, "ageGroup", gender) values (?, '20대', '여') returning id
				""".formatted(SCHEMA), UUID.class, "소비자-" + UUID.randomUUID());
	}

	private int insertCategory() {
		return this.jdbc.queryForObject("""
				insert into %s.category (depth, name, "naverCategoryCode") values (1, ?, 'T-' || gen_random_uuid()) returning id
				""".formatted(SCHEMA), Integer.class, "카테고리-" + UUID.randomUUID());
	}

	private UUID insertProduct(int categoryId) {
		UUID imageId = this.jdbc.queryForObject("""
				insert into %s."productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1024) returning id
				""".formatted(SCHEMA), UUID.class, "images/" + UUID.randomUUID() + ".png");
		return this.jdbc.queryForObject("""
				insert into %s.product ("productType", "categoryId", name, price, "unitLabel", description, "mainProductImageId")
				values ('existing', ?, '기존 상품', 2500, '1개', '소개문', ?) returning id
				""".formatted(SCHEMA), UUID.class, categoryId, imageId);
	}

	private UUID insertOrder(UUID consumerId) {
		return this.jdbc.queryForObject("""
				insert into %s."virtualOrder" ("orderNo", "consumerId", "purchasePath", "totalAmount")
				values (?, ?, 'cart', 2500) returning id
				""".formatted(SCHEMA), UUID.class, "test-" + UUID.randomUUID(), consumerId);
	}

	/** V4 모양(position 없음)으로 항목을 넣는다. V5 뒤에 부르면 position NOT NULL 위반이다. */
	private void insertItem(UUID orderId, UUID productId, String productName) {
		this.jdbc.update("""
				insert into %s."virtualOrderItem" ("virtualOrderId", "productId", quantity, "presentedPrice", "productName")
				values (?, ?, 1, 2500, ?)
				""".formatted(SCHEMA), orderId, productId, productName);
	}

	private void insertItem(UUID orderId, UUID productId, String productName, int position) {
		this.jdbc.update("""
				insert into %s."virtualOrderItem"
				  ("virtualOrderId", "productId", quantity, "presentedPrice", "productName", "position")
				values (?, ?, 1, 2500, ?, ?)
				""".formatted(SCHEMA), orderId, productId, productName, position);
	}

}
