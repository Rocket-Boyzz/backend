package com.naeilmarket.rocket.migration;

import java.math.BigDecimal;
import java.util.List;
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
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V8(상품 전체 중량 "totalAmount"·"amountUnit", ROC-180, ADR 2026-11-03-product-total-amount)이 카테고리 단위를 채우고, 기존
 * 수정본·상품은 값 없이(NULL) 두며, 값의 범위와 짝 제약을 거는지 확인한다. 공용 스키마(public)는 테스트 시작 때 최신까지 적용돼
 * 있으므로, 별도 스키마에 V7까지만 적용하고 V7 모양의 행을 넣은 뒤 나머지 마이그레이션을 적용한다
 * (ProductRevisionKeyFeaturesMigrationTests와 같은 방법).
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ProductTotalAmountMigrationTests {

	private static final String SCHEMA = "product_total_amount_v8_test";

	private static final String ICE_CREAM_CODE = "50023080";

	@Autowired
	private DataSource dataSource;

	@Autowired
	private JdbcTemplate jdbc;

	@BeforeEach
	void migrateUpToV7() {
		dropSchema();
		flyway().target("7").load().migrate();
	}

	@AfterEach
	void dropSchema() {
		this.jdbc.execute("drop schema if exists " + SCHEMA + " cascade");
	}

	@Test
	@DisplayName("ROC-180: V8은 아이스크림(50023080)만 amountUnit ml로, 나머지 카테고리와 새로 넣는 카테고리는 g로 둔다")
	void setsIceCreamToMlAndOthersToG() {
		int iceCream = insertCategory(ICE_CREAM_CODE);
		int cupNoodle = insertCategory("50001001");
		int noCode = insertCategory(null);

		// V8 당시에는 코드 없는 카테고리가 있을 수 있었다. V11(ROC-227)은 그런 행이 있으면 실패하므로 V8까지만 적용해 본다
		// (V11의 처리는 CategoryNaverCodeMigrationTests).
		flyway().target("8").load().migrate();

		assertThat(amountUnitOf(iceCream)).isEqualTo("ml");
		assertThat(amountUnitOf(cupNoodle)).isEqualTo("g");
		assertThat(amountUnitOf(noCode)).isEqualTo("g");
		assertThat(amountUnitOf(insertCategory("50002000"))).isEqualTo("g");
		assertThatThrownBy(() -> this.jdbc.update("update %s.category set \"amountUnit\" = 'kg' where id = ?"
			.formatted(SCHEMA), cupNoodle)).isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("category_amountUnit_check");
		assertThatThrownBy(() -> this.jdbc.update("update %s.category set \"amountUnit\" = null where id = ?"
			.formatted(SCHEMA), cupNoodle)).isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("amountUnit");
	}

	@Test
	@DisplayName("ROC-180: 아이스크림 카테고리 행이 없어도 V8은 실패하지 않는다")
	void succeedsWithoutIceCreamCategory() {
		assertThatCode(() -> flyway().load().migrate()).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("ROC-180: V8 전 수정본·상품의 totalAmount·amountUnit은 NULL이고, 다른 값은 그대로다")
	void leavesExistingRowsWithoutTotalAmount() {
		UUID draftId = insertDraft();
		int categoryId = insertCategory("50001001");
		UUID imageId = insertImage();
		UUID revisionId = insertRevision(draftId, categoryId, imageId);
		UUID productId = insertExistingProduct(categoryId, imageId);

		flyway().load().migrate();

		assertThat(this.jdbc.queryForMap("""
				select name, price, "totalAmount", "amountUnit" from %s."productRevision" where id = ?
				""".formatted(SCHEMA), revisionId)).containsEntry("name", "기존 수정본")
			.containsEntry("price", 3000)
			.containsEntry("totalAmount", null)
			.containsEntry("amountUnit", null);
		assertThat(this.jdbc.queryForMap("""
				select name, "totalAmount", "amountUnit" from %s.product where id = ?
				""".formatted(SCHEMA), productId)).containsEntry("name", "기존 상품")
			.containsEntry("totalAmount", null)
			.containsEntry("amountUnit", null);
	}

	@Test
	@DisplayName("ROC-180: V8 뒤 totalAmount는 0보다 큰 numeric(10,2), amountUnit은 g·ml이고, 둘은 함께 있거나 함께 없다")
	void constrainsTotalAmountAndAmountUnit() {
		flyway().load().migrate();
		UUID draftId = insertDraft();
		int categoryId = insertCategory("50001001");
		UUID imageId = insertImage();
		UUID revisionId = insertRevision(draftId, categoryId, imageId);
		UUID productId = insertExistingProduct(categoryId, imageId);

		for (String table : List.of("productRevision", "product")) {
			UUID id = "product".equals(table) ? productId : revisionId;
			assertRejected(table, id, "0", "'g'", table + "_totalAmount_check");
			assertRejected(table, id, "-1", "'g'", table + "_totalAmount_check");
			assertRejected(table, id, "600", "'kg'", table + "_amountUnit_check");
			assertRejected(table, id, "600", "null", table + "_totalAmount_amountUnit_check");
			assertRejected(table, id, "null", "'g'", table + "_totalAmount_amountUnit_check");
			setAmount(table, id, "99999999.99", "'ml'");
			assertThat(this.jdbc.queryForObject("select \"totalAmount\" from %s.\"%s\" where id = ?"
				.formatted(SCHEMA, table), BigDecimal.class, id)).isEqualByComparingTo("99999999.99");
			setAmount(table, id, "600.125", "'g'");
			assertThat(this.jdbc.queryForObject("select \"totalAmount\" from %s.\"%s\" where id = ?"
				.formatted(SCHEMA, table), BigDecimal.class, id)).as("numeric(10,2)는 소수 둘째 자리로 반올림한다")
				.isEqualByComparingTo("600.13");
			setAmount(table, id, "null", "null");
		}

		// virtualOrder."totalAmount"(주문 합계, 원)은 이름만 같은 다른 컬럼이라 뺀다.
		List<Map<String, Object>> columns = this.jdbc.queryForList("""
				select c.table_name, c.column_name, c.data_type, c.numeric_precision, c.numeric_scale,
				  col_description(format('%I.%I',c.table_schema, c.table_name)::regclass, c.ordinal_position) as comment
				from information_schema.columns c
				where c.table_schema = ? and c.column_name in ('totalAmount', 'amountUnit')
				  and c.table_name in ('category', 'productRevision', 'product')
				""", SCHEMA);
		assertThat(columns).hasSize(5).allSatisfy((c) -> assertThat(c.get("comment")).isNotNull());
		assertThat(columns).filteredOn((c) -> "totalAmount".equals(c.get("column_name")))
			.hasSize(2)
			.allSatisfy((c) -> assertThat(c).containsEntry("data_type", "numeric")
				.containsEntry("numeric_precision", 10)
				.containsEntry("numeric_scale", 2));
	}

	private void assertRejected(String table, UUID id, String totalAmount, String amountUnit, String constraint) {
		assertThatThrownBy(() -> setAmount(table, id, totalAmount, amountUnit))
			.as("%s totalAmount=%s amountUnit=%s", table, totalAmount, amountUnit)
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining(constraint);
	}

	private void setAmount(String table, UUID id, String totalAmount, String amountUnit) {
		this.jdbc.update("update %s.\"%s\" set \"totalAmount\" = %s, \"amountUnit\" = %s where id = ?".formatted(SCHEMA,
				table, totalAmount, amountUnit), id);
	}

	private FluentConfiguration flyway() {
		return Flyway.configure().dataSource(this.dataSource).schemas(SCHEMA).locations("classpath:db/migration");
	}

	private String amountUnitOf(int categoryId) {
		return this.jdbc.queryForObject("select \"amountUnit\" from %s.category where id = ?".formatted(SCHEMA),
				String.class, categoryId);
	}

	private UUID insertDraft() {
		UUID companyId = this.jdbc.queryForObject("""
				insert into %s.company (name, "bizRegNo", "loginId", "passwordHash")
				values ('가온식품', '1234567890', ?, 'unused') returning id
				""".formatted(SCHEMA), UUID.class, "co_" + UUID.randomUUID().toString().substring(0, 8));
		return this.jdbc.queryForObject("""
				insert into %s."productDraft" ("companyId", "entryPath") values (?, 'direct') returning id
				""".formatted(SCHEMA), UUID.class, companyId);
	}

	/** V7 모양(totalAmount·amountUnit 없음)으로 수정본을 넣는다. */
	private UUID insertRevision(UUID draftId, int categoryId, UUID imageId) {
		return this.jdbc.queryForObject("""
				insert into %s."productRevision"
				  ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel", "keyFeatures", description,
				   "mainProductImageId")
				values (?, 1, '기존 수정본', ?, 3000, '120g×5', '간편 조리', '설명', ?) returning id
				""".formatted(SCHEMA), UUID.class, draftId, categoryId, imageId);
	}

	/** V7 모양으로 기존 상품(existing)을 넣는다. */
	private UUID insertExistingProduct(int categoryId, UUID imageId) {
		return this.jdbc.queryForObject("""
				insert into %s.product ("productType", "categoryId", name, price, "unitLabel", description,
				  "mainProductImageId")
				values ('existing', ?, '기존 상품', 4500, '120g×5', '소개문', ?) returning id
				""".formatted(SCHEMA), UUID.class, categoryId, imageId);
	}

	private int insertCategory(String naverCategoryCode) {
		return this.jdbc.queryForObject("""
				insert into %s.category (depth, name, "naverCategoryCode") values (1, ?, ?) returning id
				""".formatted(SCHEMA), Integer.class, "카테고리-" + UUID.randomUUID(), naverCategoryCode);
	}

	private UUID insertImage() {
		return this.jdbc.queryForObject("""
				insert into %s."productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1024) returning id
				""".formatted(SCHEMA), UUID.class, "images/" + UUID.randomUUID() + ".png");
	}

}
