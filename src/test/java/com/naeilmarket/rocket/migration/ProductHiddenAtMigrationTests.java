package com.naeilmarket.rocket.migration;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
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
 * V6(상품 내린 시각 "hiddenAt", ROC-178)가 이미 내린 상품에 내린 시각을 채우고, 진열 상태와 내린 시각이 늘 함께 가도록 막는지 확인한다.
 * 공용 스키마(public)는 테스트 시작 때 최신까지 적용돼 있으므로, 별도 스키마에 V5까지만 적용하고 hiddenAt 없는 상품을 넣은 뒤 나머지
 * 마이그레이션을 적용한다(VirtualOrderItemPositionMigrationTests와 같은 방법).
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ProductHiddenAtMigrationTests {

	private static final String SCHEMA = "product_hidden_at_v6_test";

	private static final Instant LISTED_AT = Instant.parse("2026-10-26T01:00:00Z");

	private static final Instant HIDDEN_UPDATED_AT = Instant.parse("2026-11-04T15:00:00Z");

	@Autowired
	private DataSource dataSource;

	@Autowired
	private JdbcTemplate jdbc;

	@BeforeEach
	void migrateUpToV5() {
		dropSchema();
		flyway().target("5").load().migrate();
	}

	@AfterEach
	void dropSchema() {
		this.jdbc.execute("drop schema if exists " + SCHEMA + " cascade");
	}

	@Test
	@DisplayName("ROC-178: V6는 이미 내린 상품의 hiddenAt을 updatedAt으로 채우고, 진열 중 상품은 NULL로 둔다")
	void fillsHiddenAtFromUpdatedAtForHiddenProducts() {
		int categoryId = insertCategory();
		UUID listed = insertProduct(categoryId, "listed", LISTED_AT);
		UUID hidden = insertProduct(categoryId, "hidden", HIDDEN_UPDATED_AT);

		flyway().load().migrate();

		assertThat(hiddenAt(listed)).isNull();
		assertThat(hiddenAt(hidden)).isEqualTo(HIDDEN_UPDATED_AT);
	}

	@Test
	@DisplayName("ROC-178: V6 뒤에는 hidden이면 hiddenAt이 있어야 하고 listed면 hiddenAt이 없어야 한다(product_hiddenAt_check)")
	void hiddenAtGoesWithHiddenStatus() {
		flyway().load().migrate();
		int categoryId = insertCategory();
		UUID product = insertProduct(categoryId, "listed", LISTED_AT);

		assertThatThrownBy(() -> update("set status = 'hidden'", product))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("product_hiddenAt_check");
		assertThatThrownBy(() -> update("set \"hiddenAt\" = now()", product))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("product_hiddenAt_check");
		update("set status = 'hidden', \"hiddenAt\" = now()", product);
		// 다시 진열하는 경로가 생기면 hiddenAt을 NULL로 되돌려야 한다(지표 정의 ROC-157 3.1절).
		assertThatThrownBy(() -> update("set status = 'listed'", product))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("product_hiddenAt_check");
		update("set status = 'listed', \"hiddenAt\" = null", product);
	}

	private FluentConfiguration flyway() {
		return Flyway.configure().dataSource(this.dataSource).schemas(SCHEMA).locations("classpath:db/migration");
	}

	private Instant hiddenAt(UUID productId) {
		OffsetDateTime value = this.jdbc.queryForObject("""
				select "hiddenAt" from %s.product where id = ?
				""".formatted(SCHEMA), OffsetDateTime.class, productId);
		return (value != null) ? value.toInstant() : null;
	}

	private void update(String set, UUID productId) {
		this.jdbc.update("update %s.product %s where id = ?".formatted(SCHEMA, set), productId);
	}

	private int insertCategory() {
		return this.jdbc.queryForObject("""
				insert into %s.category (depth, name, "naverCategoryCode") values (1, ?, 'T-' || gen_random_uuid()) returning id
				""".formatted(SCHEMA), Integer.class, "카테고리-" + UUID.randomUUID());
	}

	/** V5 모양(hiddenAt 없음)으로 기존 상품을 넣는다. 내린 상품의 updatedAt은 내린 시각이다(ROC-131 내리기만 updatedAt을 바꾼다). */
	private UUID insertProduct(int categoryId, String status, Instant updatedAt) {
		UUID imageId = this.jdbc.queryForObject("""
				insert into %s."productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1024) returning id
				""".formatted(SCHEMA), UUID.class, "images/" + UUID.randomUUID() + ".png");
		return this.jdbc.queryForObject("""
				insert into %s.product ("productType", "categoryId", name, price, "unitLabel", description,
				  "mainProductImageId", status, "listedAt", "createdAt", "updatedAt")
				values ('existing', ?, '기존 상품', 2500, '1개', '소개문', ?, ?, ?, ?, ?) returning id
				""".formatted(SCHEMA), UUID.class, categoryId, imageId, status, utc(LISTED_AT), utc(LISTED_AT),
				utc(updatedAt));
	}

	private static OffsetDateTime utc(Instant instant) {
		return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
	}

}
