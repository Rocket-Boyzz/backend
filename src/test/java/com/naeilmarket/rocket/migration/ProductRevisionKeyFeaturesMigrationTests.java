package com.naeilmarket.rocket.migration;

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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V7(수정본 핵심 특징 "keyFeatures", ROC-172, 공통 ADR-033)이 기존 수정본의 keyFeatures·description을 companyDescription으로
 * 채우고, 두 컬럼을 NOT NULL로 바꾼 뒤 companyDescription을 지우는지 확인한다. 공용 스키마(public)는 테스트 시작 때 최신까지 적용돼
 * 있으므로, 별도 스키마에 V6까지만 적용하고 V6 모양의 수정본을 넣은 뒤 나머지 마이그레이션을 적용한다(ProductHiddenAtMigrationTests와
 * 같은 방법).
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ProductRevisionKeyFeaturesMigrationTests {

	private static final String SCHEMA = "revision_key_features_v7_test";

	@Autowired
	private DataSource dataSource;

	@Autowired
	private JdbcTemplate jdbc;

	@BeforeEach
	void migrateUpToV6() {
		dropSchema();
		flyway().target("6").load().migrate();
	}

	@AfterEach
	void dropSchema() {
		this.jdbc.execute("drop schema if exists " + SCHEMA + " cascade");
	}

	@Test
	@DisplayName("ROC-172: V7은 description이 NULL·공백뿐인 수정본은 companyDescription으로 채우고 있는 수정본은 그대로 두며, keyFeatures는 모두 companyDescription으로 채운다")
	void fillsKeyFeaturesAndDescriptionFromCompanyDescription() {
		UUID draftId = insertDraft();
		UUID withoutDescription = insertV6Revision(draftId, 1, "기업 설명 1", null);
		UUID blankDescription = insertV6Revision(draftId, 2, "기업 설명 2", " \t");
		UUID withDescription = insertV6Revision(draftId, 3, "기업 설명 3", "소비자용 소개문");

		flyway().load().migrate();

		assertThat(revision(withoutDescription)).containsEntry("keyFeatures", "기업 설명 1")
			.containsEntry("description", "기업 설명 1");
		assertThat(revision(blankDescription)).containsEntry("keyFeatures", "기업 설명 2")
			.containsEntry("description", "기업 설명 2");
		assertThat(revision(withDescription)).containsEntry("keyFeatures", "기업 설명 3")
			.containsEntry("description", "소비자용 소개문");
	}

	@Test
	@DisplayName("ROC-172: V7 뒤 productRevision에는 companyDescription 컬럼이 없고 keyFeatures·description은 NOT NULL이다")
	void dropsCompanyDescriptionAndRequiresKeyFeaturesAndDescription() {
		flyway().load().migrate();

		List<Map<String, Object>> columns = this.jdbc.queryForList("""
				select column_name, is_nullable from information_schema.columns
				where table_schema = ? and table_name = 'productRevision'
				""", SCHEMA);
		assertThat(columns).extracting((c) -> c.get("column_name")).doesNotContain("companyDescription");
		assertThat(columns).filteredOn((c) -> List.of("keyFeatures", "description").contains(c.get("column_name")))
			.hasSize(2)
			.allSatisfy((c) -> assertThat(c).containsEntry("is_nullable", "NO"));

		UUID draftId = insertDraft();
		assertThatThrownBy(() -> insertV7Revision(draftId, 1, null, "설명"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("keyFeatures");
		assertThatThrownBy(() -> insertV7Revision(draftId, 1, "특징", null))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("description");
		insertV7Revision(draftId, 1, "특징", "설명");
	}

	private FluentConfiguration flyway() {
		return Flyway.configure().dataSource(this.dataSource).schemas(SCHEMA).locations("classpath:db/migration");
	}

	private Map<String, Object> revision(UUID revisionId) {
		return this.jdbc.queryForMap("""
				select "keyFeatures", description from %s."productRevision" where id = ?
				""".formatted(SCHEMA), revisionId);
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

	/** V6 모양(companyDescription 필수, description 선택, keyFeatures 없음)으로 기존 수정본을 넣는다. */
	private UUID insertV6Revision(UUID draftId, int revisionNo, String companyDescription, String description) {
		return this.jdbc.queryForObject("""
				insert into %s."productRevision"
				  ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel", "companyDescription",
				   description, "mainProductImageId")
				values (?, ?, '기존 수정본', ?, 3000, '120g', ?, ?, ?) returning id
				""".formatted(SCHEMA), UUID.class, draftId, revisionNo, insertCategory(), companyDescription,
				description, insertImage());
	}

	private void insertV7Revision(UUID draftId, int revisionNo, String keyFeatures, String description) {
		this.jdbc.update("""
				insert into %s."productRevision"
				  ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel", "keyFeatures", description,
				   "mainProductImageId")
				values (?, ?, '새 수정본', ?, 3000, '120g', ?, ?, ?)
				""".formatted(SCHEMA), draftId, revisionNo, insertCategory(), keyFeatures, description,
				insertImage());
	}

	private int insertCategory() {
		return this.jdbc.queryForObject("""
				insert into %s.category (depth, name, "naverCategoryCode") values (1, ?, 'T-' || gen_random_uuid()) returning id
				""".formatted(SCHEMA), Integer.class, "카테고리-" + UUID.randomUUID());
	}

	private UUID insertImage() {
		return this.jdbc.queryForObject("""
				insert into %s."productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1024) returning id
				""".formatted(SCHEMA), UUID.class, "images/" + UUID.randomUUID() + ".png");
	}

}
