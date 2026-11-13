package com.naeilmarket.rocket.migration;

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
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * ROC-228: V12가 카테고리 49개(식품 → 5개 → 세부 43개)와 네이버 쇼핑 코드를 넣는지 확인한다(공통 ADR-032 결정 2, ADR
 * 2026-11-06-category-seed).
 *
 * <p>
 * 별도 스키마에 V11까지만 적용하고 V11 모양의 행을 넣은 뒤 나머지를 적용한다(CategoryNaverCodeMigrationTests와 같은 방법). 빈 DB와 이미
 * 카테고리가 있는 DB를 모두 본다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class CategorySeedMigrationTests {

	private static final String SCHEMA = "category_seed_v12_test";

	private static final String FOOD = "50000006";

	private static final String NOODLES = "50013960";

	private static final String CUP_NOODLE = "50014000";

	private static final String ICE_CREAM = "50023080";

	@Autowired
	private DataSource dataSource;

	@Autowired
	private JdbcTemplate jdbc;

	@BeforeEach
	void migrateUpToV11() {
		dropSchema();
		flyway().target("11").load().migrate();
	}

	@AfterEach
	void dropSchema() {
		this.jdbc.execute("drop schema if exists " + SCHEMA + " cascade");
	}

	@Test
	@DisplayName("ROC-228: 빈 DB에는 마이그레이션만으로 카테고리 49개(1·5·43)가 CSV의 id·코드·트리 그대로 생기고 모두 열려 있다")
	void seedsEmptyDatabase() {
		flyway().load().migrate();

		assertThat(this.jdbc.queryForList("select depth, count(*) as n from %s.category group by depth order by depth"
			.formatted(SCHEMA))).containsExactly(Map.of("depth", 1, "n", 1L), Map.of("depth", 2, "n", 5L),
					Map.of("depth", 3, "n", 43L));
		// 식품(1) > 라면/면류(4) > 컵라면(39)
		assertThat(row(CUP_NOODLE)).containsEntry("id", 39)
			.containsEntry("name", "컵라면")
			.containsEntry("depth", 3)
			.containsEntry("parentCategoryId", 4)
			.containsEntry("isOpen", true)
			.containsEntry("amountUnit", "g");
		assertThat(row(NOODLES)).containsEntry("id", 4).containsEntry("name", "라면/면류").containsEntry("parentCategoryId", 1);
		assertThat(row(FOOD)).containsEntry("id", 1).containsEntry("parentCategoryId", null);
		assertThat(row(ICE_CREAM)).containsEntry("id", 58).containsEntry("amountUnit", "ml");
		assertThat(count("select count(*) from %s.category where \"isOpen\" = false")).isZero();
		// 세부 카테고리는 모두 depth 2 아래에 있다
		assertThat(count("""
				select count(*) from %s.category c join %s.category p on p.id = c."parentCategoryId"
				where c.depth = 3 and p.depth = 2
				""")).isEqualTo(43);
	}

	@Test
	@DisplayName("ROC-228: 시드 뒤 새로 넣는 카테고리는 시드 id(최대 59) 다음 번호를 받는다")
	void identityContinuesAfterSeed() {
		flyway().load().migrate();

		int id = this.jdbc.queryForObject("""
				insert into %s.category (depth, name, "naverCategoryCode") values (1, ?, ?) returning id
				""".formatted(SCHEMA), Integer.class, "새 대분류-" + UUID.randomUUID(), "T-" + UUID.randomUUID());

		assertThat(id).isGreaterThan(59);
	}

	@Test
	@DisplayName("ROC-228: 같은 코드가 이미 있으면 새로 넣지 않고 이름·상위·정렬·단위만 맞추며 id와 isOpen(운영자 설정)은 그대로 둔다")
	void upsertsByCodeKeepingIdAndIsOpen() {
		// 시드와 상관없는 카테고리가 id 1을 먼저 차지하고, 식품·라면/면류·컵라면이 다른 id·이름으로 이미 있다(손으로 넣은 환경)
		int other = insertOld(null, 1, "운영자 대분류-" + UUID.randomUUID(), "T-" + UUID.randomUUID(), true);
		int food = insertOld(null, 1, "식품(옛 이름)", FOOD, true);
		int noodles = insertOld(food, 2, "라면", NOODLES, false);
		int cup = insertOld(noodles, 3, "컵라면(옛)", CUP_NOODLE, false);

		assertThatCode(() -> flyway().load().migrate()).doesNotThrowAnyException();

		assertThat(count("select count(*) from %s.category")).isEqualTo(49 + 1);
		assertThat(count("select count(*) from %s.category where \"naverCategoryCode\" = '" + CUP_NOODLE + "'"))
			.isEqualTo(1);
		assertThat(row(FOOD)).containsEntry("id", food).containsEntry("name", "식품");
		assertThat(row(NOODLES)).containsEntry("id", noodles)
			.containsEntry("name", "라면/면류")
			.containsEntry("parentCategoryId", food)
			.containsEntry("isOpen", false);
		assertThat(row(CUP_NOODLE)).containsEntry("id", cup)
			.containsEntry("name", "컵라면")
			.containsEntry("parentCategoryId", noodles)
			.containsEntry("isOpen", false);
		// 다른 시드 카테고리는 새로 들어오고, 상위는 코드로 찾은 행(기존 식품)을 가리킨다
		assertThat(row("50014240")).containsEntry("name", "밀키트").containsEntry("parentCategoryId", food);
		assertThat(this.jdbc.queryForObject("select id from %s.category where id = ?".formatted(SCHEMA), Integer.class,
				other))
			.isEqualTo(other);
	}

	private Map<String, Object> row(String code) {
		return this.jdbc.queryForMap("""
				select id, "parentCategoryId", depth, name, "isOpen", "amountUnit" from %s.category
				where "naverCategoryCode" = ?
				""".formatted(SCHEMA), code);
	}

	private int count(String sql) {
		return this.jdbc.queryForObject(sql.replace("%s", SCHEMA), Integer.class);
	}

	private int insertOld(Integer parentId, int depth, String name, String code, boolean isOpen) {
		return this.jdbc.queryForObject("""
				insert into %s.category ("parentCategoryId", depth, name, "naverCategoryCode", "isOpen")
				values (?, ?, ?, ?, ?) returning id
				""".formatted(SCHEMA), Integer.class, parentId, depth, name, code, isOpen);
	}

	private FluentConfiguration flyway() {
		return Flyway.configure().dataSource(this.dataSource).schemas(SCHEMA).locations("classpath:db/migration");
	}

}
