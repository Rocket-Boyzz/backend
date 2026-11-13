package com.naeilmarket.rocket.migration;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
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
 * V9(카테고리 가격 통계 중앙값 "medianPrice", ROC-123, ADR 2026-11-03-category-price-stats)가 컬럼을 더하고, 상태와 네 가격 칸의 짝
 * 제약·분위수 순서 제약을 걸고, 표·컬럼 설명을 100g(ml)당 기준으로 고치는지 확인한다. 별도 스키마에 V8까지만 적용하고 V8 모양의 행을
 * 넣은 뒤 나머지 마이그레이션을 적용한다(ProductTotalAmountMigrationTests와 같은 방법).
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class CategoryPriceStatMedianMigrationTests {

	private static final String SCHEMA = "category_price_stat_v9_test";

	@Autowired
	private DataSource dataSource;

	@Autowired
	private JdbcTemplate jdbc;

	@BeforeEach
	void migrateUpToV8() {
		dropSchema();
		flyway().target("8").load().migrate();
	}

	@AfterEach
	void dropSchema() {
		this.jdbc.execute("drop schema if exists " + SCHEMA + " cascade");
	}

	@Test
	@DisplayName("ROC-123: V9 전 가격 칸이 모두 NULL인 insufficient 행은 그대로 남고 medianPrice는 NULL이다")
	void keepsExistingInsufficientRows() {
		int categoryId = insertCategory();
		UUID id = this.jdbc.queryForObject("""
				insert into %s."categoryPriceStat" ("categoryId", "sampleCount", "sampleProductIds", "methodVersion", status)
				values (?, 2, '{}', 'v0', 'insufficient') returning id
				""".formatted(SCHEMA), UUID.class, categoryId);

		flyway().load().migrate();

		assertThat(this.jdbc.queryForMap("""
				select "sampleCount", "medianPrice", status from %s."categoryPriceStat" where id = ?
				""".formatted(SCHEMA), id)).containsEntry("sampleCount", 2)
			.containsEntry("medianPrice", null)
			.containsEntry("status", "insufficient");
	}

	@Test
	@DisplayName("ROC-123: V9 전 가격이 든 행(V1 방식 ok 행, 참고 범위만 있는 insufficient 행)이 있으면 V9가 실패하고 V8에 머문다")
	void failsWhenPreV9RowsHavePrices() {
		int categoryId = insertCategory();
		// V1 CHECK는 avgPrice만 봐서 두 행 모두 V8까지는 들어간다.
		insertPreV9Stat(categoryId, "ok", "1700", "1370", "1888");
		insertPreV9Stat(categoryId, "insufficient", "null", "1370", "null");

		assertThatThrownBy(() -> flyway().load().migrate()).isInstanceOf(FlywayException.class)
			.hasMessageContaining("categoryPriceStat_prices_check");
		assertThat(currentVersion()).isEqualTo("8");
		assertThat(this.jdbc.queryForObject("select count(*) from %s.\"categoryPriceStat\"".formatted(SCHEMA),
				Integer.class)).as("행을 지우지 않는다").isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-123: V9 전 참고 범위만 든 insufficient 행 하나만 있어도 V9가 실패한다")
	void failsWhenPreV9InsufficientRowHasPrice() {
		insertPreV9Stat(insertCategory(), "insufficient", "null", "null", "2000");

		assertThatThrownBy(() -> flyway().load().migrate()).isInstanceOf(FlywayException.class)
			.hasMessageContaining("categoryPriceStat_prices_check");
		assertThat(currentVersion()).isEqualTo("8");
	}

	@Test
	@DisplayName("ROC-123: V9 뒤 ok는 네 가격이 모두 있고 insufficient는 모두 NULL이며, 25% ≤ 중앙값 ≤ 75%다")
	void constrainsStatusAndPrices() {
		flyway().load().migrate();
		int categoryId = insertCategory();

		assertThatCode(() -> insertStat(categoryId, "ok", "1863", "1370", "1888", "1700")).doesNotThrowAnyException();
		assertThatCode(() -> insertStat(categoryId, "insufficient", "null", "null", "null", "null"))
			.doesNotThrowAnyException();
		// 평균은 참고값이라 범위 밖이어도 된다(ai 문서 3절 스프 예시).
		assertThatCode(() -> insertStat(categoryId, "ok", "1933", "1725", "2475", "2732")).doesNotThrowAnyException();

		assertRejected(categoryId, "ok", "null", "1370", "1888", "1700", "categoryPriceStat_prices_check");
		assertRejected(categoryId, "ok", "1863", "null", "1888", "1700", "categoryPriceStat_prices_check");
		assertRejected(categoryId, "ok", "1863", "1370", "null", "1700", "categoryPriceStat_prices_check");
		assertRejected(categoryId, "ok", "1863", "1370", "1888", "null", "categoryPriceStat_prices_check");
		assertRejected(categoryId, "insufficient", "1863", "null", "null", "null", "categoryPriceStat_prices_check");
		assertRejected(categoryId, "insufficient", "null", "null", "null", "1700", "categoryPriceStat_prices_check");
		assertRejected(categoryId, "ok", "1300", "1370", "1888", "1700", "categoryPriceStat_price_order_check");
		assertRejected(categoryId, "ok", "1900", "1370", "1888", "1700", "categoryPriceStat_price_order_check");
	}

	@Test
	@DisplayName("ROC-123: V1의 avgPrice 기준 CHECK는 없어지고, medianPrice는 integer이며 표·가격 컬럼 설명은 100g(ml)당 기준이다")
	void replacesCheckAndComments() {
		flyway().load().migrate();

		List<String> checks = this.jdbc.queryForList("""
				select conname from pg_constraint
				where conrelid = format('%I.%I', ?::text, 'categoryPriceStat')::regclass and contype = 'c'
				""", String.class, SCHEMA);
		assertThat(checks).doesNotContain("categoryPriceStat_check")
			.contains("categoryPriceStat_prices_check", "categoryPriceStat_price_order_check");

		Map<String, Object> median = this.jdbc.queryForMap("""
				select data_type from information_schema.columns
				where table_schema = ? and table_name = 'categoryPriceStat' and column_name = 'medianPrice'
				""", SCHEMA);
		assertThat(median).containsEntry("data_type", "integer");

		String table = this.jdbc.queryForObject(
				"select obj_description(format('%I.%I', ?::text, 'categoryPriceStat')::regclass, 'pg_class')",
				String.class, SCHEMA);
		assertThat(table).contains("100g").doesNotContain("낱개");
		for (String column : List.of("medianPrice", "refLowPrice", "refHighPrice", "avgPrice")) {
			assertThat(columnComment(column)).as(column).contains("100g");
		}
		assertThat(columnComment("refLowPrice")).contains("25%");
		assertThat(columnComment("refHighPrice")).contains("75%");
		assertThat(columnComment("methodVersion")).contains("v1-per100-median-iqr");
	}

	private String columnComment(String column) {
		return this.jdbc.queryForObject("""
				select col_description(format('%I.%I', table_schema, table_name)::regclass, ordinal_position)
				from information_schema.columns
				where table_schema = ? and table_name = 'categoryPriceStat' and column_name = ?
				""", String.class, SCHEMA, column);
	}

	private void assertRejected(int categoryId, String status, String median, String low, String high, String avg,
			String constraint) {
		assertThatThrownBy(() -> insertStat(categoryId, status, median, low, high, avg))
			.as("%s median=%s low=%s high=%s avg=%s", status, median, low, high, avg)
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining(constraint);
	}

	private void insertStat(int categoryId, String status, String median, String low, String high, String avg) {
		this.jdbc.update("""
				insert into %s."categoryPriceStat" ("categoryId", "sampleCount", "medianPrice", "refLowPrice",
				  "refHighPrice", "avgPrice", "sampleProductIds", "methodVersion", status)
				values (?, 13, %s, %s, %s, %s, '{}', 'v1-per100-median-iqr', ?)
				""".formatted(SCHEMA, median, low, high, avg), categoryId, status);
	}

	/** V8 모양(medianPrice 없음)으로 통계 행을 넣는다. */
	private void insertPreV9Stat(int categoryId, String status, String avg, String low, String high) {
		this.jdbc.update("""
				insert into %s."categoryPriceStat" ("categoryId", "sampleCount", "avgPrice", "refLowPrice", "refHighPrice",
				  "sampleProductIds", "methodVersion", status)
				values (?, 13, %s, %s, %s, '{}', 'v0', ?)
				""".formatted(SCHEMA, avg, low, high), categoryId, status);
	}

	private String currentVersion() {
		return flyway().load().info().current().getVersion().getVersion();
	}

	private int insertCategory() {
		return this.jdbc.queryForObject("""
				insert into %s.category (depth, name, "naverCategoryCode") values (1, ?, 'T-' || gen_random_uuid()) returning id
				""".formatted(SCHEMA), Integer.class, "카테고리-" + UUID.randomUUID());
	}

	private FluentConfiguration flyway() {
		return Flyway.configure().dataSource(this.dataSource).schemas(SCHEMA).locations("classpath:db/migration");
	}

}
