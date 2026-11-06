package com.naeilmarket.rocket.migration;

import java.util.List;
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
 * ROC-227: V11이 {@code category."naverCategoryCode"}를 NOT NULL·UNIQUE·공백 금지로 바꾸는지 확인한다(공통 ADR-032 결정 1, ADR
 * 2026-11-06-category-naver-code-constraint).
 *
 * <p>
 * 제약 자체는 최신까지 적용된 공용 스키마(public)에서 본다. 기존 데이터 처리는 별도 스키마에 V10까지만 적용하고 V10 모양의 행을 넣은 뒤
 * 나머지를 적용해 본다(ProductTotalAmountMigrationTests와 같은 방법). 카테고리 코드는 테스트끼리 겹치지 않게 매번 새로 만든다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class CategoryNaverCodeMigrationTests {

	private static final String SCHEMA = "category_naver_code_v11_test";

	@Autowired
	private DataSource dataSource;

	@Autowired
	private JdbcTemplate jdbc;

	@BeforeEach
	void migrateUpToV10() {
		dropSchema();
		flyway().target("10").load().migrate();
	}

	@AfterEach
	void dropSchema() {
		this.jdbc.execute("drop schema if exists " + SCHEMA + " cascade");
	}

	// ===== 최신 스키마의 제약 =====

	@Test
	@DisplayName("ROC-227: 네이버 코드가 없는(NULL) 카테고리는 넣을 수 없다")
	void rejectsNullCode() {
		assertThatThrownBy(() -> insertPublicCategory(null)).isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	@DisplayName("ROC-227: 네이버 코드가 빈 문자열이거나 공백뿐인 카테고리는 넣을 수 없다")
	void rejectsBlankCode() {
		assertThatThrownBy(() -> insertPublicCategory("")).isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> insertPublicCategory("   ")).isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	@DisplayName("ROC-227: 같은 네이버 코드를 두 카테고리에 넣을 수 없고, 있는 카테고리의 코드를 다른 카테고리 코드로 바꿀 수도 없다")
	void rejectsDuplicateCode() {
		String code = uniqueCode();
		int first = insertPublicCategory(code);
		int second = insertPublicCategory(uniqueCode());

		assertThatThrownBy(() -> insertPublicCategory(code)).isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(
				() -> this.jdbc.update("update category set \"naverCategoryCode\" = ? where id = ?", code, second))
			.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(
				() -> this.jdbc.update("update category set \"naverCategoryCode\" = null where id = ?", first))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	@DisplayName("ROC-227: 코드 기준 upsert(on conflict (\"naverCategoryCode\"))를 쓸 수 있다")
	void supportsUpsertByCode() {
		String code = uniqueCode();
		int id = insertPublicCategory(code);

		this.jdbc.update("""
				insert into category (depth, name, "naverCategoryCode") values (1, ?, ?)
				on conflict ("naverCategoryCode") do update set name = excluded.name
				""", "바뀐 이름-" + UUID.randomUUID(), code);

		assertThat(this.jdbc.queryForObject("select count(*) from category where \"naverCategoryCode\" = ?",
				Integer.class, code))
			.isEqualTo(1);
		assertThat(this.jdbc.queryForObject("select name from category where id = ?", String.class, id))
			.startsWith("바뀐 이름-");
	}

	// ===== 기존 데이터(V10 모양)에 V11 적용 =====

	@Test
	@DisplayName("ROC-227: 기존 카테고리 코드가 모두 있고 겹치지 않으면 V11이 적용되고 행은 그대로다")
	void appliesWhenCodesAreClean() {
		int a = insertOldCategory("50001867");
		int b = insertOldCategory("50001868");

		assertThatCode(() -> flyway().load().migrate()).doesNotThrowAnyException();

		assertThat(this.jdbc.queryForList("select \"naverCategoryCode\" from %s.category where id in (?, ?) order by id"
			.formatted(SCHEMA), String.class, a, b)).containsExactly("50001867", "50001868");
		assertThat(appliedVersions()).contains("11");
	}

	@Test
	@DisplayName("ROC-227: 코드가 없거나(NULL·공백) 겹치는 기존 카테고리가 있으면 V11은 그 수를 알리며 실패하고 아무것도 바꾸지 않는다")
	void failsWithoutChangingDataWhenCodesAreMissingOrDuplicated() {
		insertOldCategory(null);
		insertOldCategory("  ");
		insertOldCategory("50001867");
		insertOldCategory("50001867");

		assertThatThrownBy(() -> flyway().load().migrate()).hasMessageContaining("V11")
			.hasMessageContaining("missing=2")
			.hasMessageContaining("duplicated=1");

		assertThat(appliedVersions()).doesNotContain("11");
		assertThat(this.jdbc.queryForObject(
				"select count(*) from %s.category where \"naverCategoryCode\" is null".formatted(SCHEMA), Integer.class))
			.isEqualTo(1);
		// 제약이 걸리지 않았다: 코드 없는 행을 더 넣을 수 있다.
		assertThatCode(() -> insertOldCategory(null)).doesNotThrowAnyException();
	}

	private int insertPublicCategory(String code) {
		return this.jdbc.queryForObject("""
				insert into category (depth, name, "naverCategoryCode") values (1, ?, ?) returning id
				""", Integer.class, "카테고리-" + UUID.randomUUID(), code);
	}

	private int insertOldCategory(String code) {
		return this.jdbc.queryForObject("""
				insert into %s.category (depth, name, "naverCategoryCode") values (1, ?, ?) returning id
				""".formatted(SCHEMA), Integer.class, "카테고리-" + UUID.randomUUID(), code);
	}

	private List<String> appliedVersions() {
		return this.jdbc.queryForList(
				"select version from %s.flyway_schema_history where success".formatted(SCHEMA), String.class);
	}

	private static String uniqueCode() {
		return "T-" + UUID.randomUUID();
	}

	private FluentConfiguration flyway() {
		return Flyway.configure().dataSource(this.dataSource).schemas(SCHEMA).locations("classpath:db/migration");
	}

}
