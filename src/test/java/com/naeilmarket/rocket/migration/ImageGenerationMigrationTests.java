package com.naeilmarket.rocket.migration;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import com.naeilmarket.rocket.TestcontainersConfiguration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ROC-303: V13이 {@code "productImage"."imageType"}에 {@code generated}를 더하고 생성 기록 표 {@code "productImageGeneration"}을 만드는지
 * 확인한다. 새 표·제약 추가라 기존 행을 옮길 일이 없어 공용 스키마(최신까지 적용됨)에서 확인한다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ImageGenerationMigrationTests {

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	@DisplayName("ROC-303: imageType은 upload·internal·generated만 받고 그 밖의 값은 거절한다")
	void imageTypeAllowsGenerated() {
		UUID companyId = insertCompany();

		for (String type : List.of("upload", "generated")) {
			insertImage(companyId, type);
		}
		insertImage(null, "internal");
		assertThatThrownBy(() -> insertImage(companyId, "ai")).isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	@DisplayName("ROC-303: productImageGeneration은 지정한 컬럼·형식·NOT NULL로 만들어지고 status는 requested·completed·failed만 받는다")
	void generationTableColumns() {
		List<String> columns = this.jdbc.queryForList("""
				select column_name || ':' || data_type || ':' || is_nullable from information_schema.columns
				where table_name = 'productImageGeneration' and table_schema = current_schema() order by ordinal_position
				""", String.class);

		assertThat(columns).containsExactlyInAnyOrder("id:uuid:NO", "companyId:uuid:NO", "generationGroupId:uuid:NO",
				"inputHash:text:NO", "aiJobId:text:NO", "status:text:NO", "productImageId:uuid:YES",
				"createdAt:timestamp with time zone:NO", "completedAt:timestamp with time zone:YES");

		UUID companyId = insertCompany();
		for (String status : List.of("requested", "completed", "failed")) {
			insertGeneration(companyId, status, null);
		}
		assertThatThrownBy(() -> insertGeneration(companyId, "done", null))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	@DisplayName("ROC-303: 생성 기록은 기업을 가리키는 외래 키가 있고, 이미지를 지우면 productImageId만 NULL이 된다(on delete set null)")
	void foreignKeys() {
		UUID companyId = insertCompany();
		UUID imageId = insertImage(companyId, "generated");
		UUID generationId = insertGeneration(companyId, "completed", imageId);

		assertThatThrownBy(() -> insertGeneration(UUID.randomUUID(), "requested", null))
			.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> insertGeneration(companyId, "completed", UUID.randomUUID()))
			.isInstanceOf(DataIntegrityViolationException.class);

		this.jdbc.update("delete from \"productImage\" where id = ?", imageId);

		assertThat(this.jdbc.queryForObject("select \"productImageId\" from \"productImageGeneration\" where id = ?",
				UUID.class, generationId))
			.isNull();
		assertThat(this.jdbc.queryForObject("select status from \"productImageGeneration\" where id = ?", String.class,
				generationId))
			.isEqualTo("completed");
	}

	@Test
	@DisplayName("ROC-303: (generationGroupId, createdAt)·(companyId, createdAt) 인덱스가 있다")
	void indexes() {
		List<String> definitions = this.jdbc.queryForList("""
				select indexdef from pg_indexes where tablename = 'productImageGeneration' and schemaname = current_schema()
				""", String.class);

		assertThat(definitions).anyMatch((def) -> def.contains("(\"generationGroupId\", \"createdAt\")"));
		assertThat(definitions).anyMatch((def) -> def.contains("(\"companyId\", \"createdAt\")"));
	}

	@Test
	@DisplayName("ROC-303: 표·컬럼 설명이 달려 있고 imageType 설명은 더 이상 'Should 구현 시 추가'가 아니다")
	void comments() {
		assertThat(this.jdbc.queryForObject("select obj_description('\"productImageGeneration\"'::regclass, 'pg_class')",
				String.class))
			.isNotBlank();
		Integer commentedColumns = this.jdbc.queryForObject("""
				select count(*) from pg_description d join pg_attribute a on a.attrelid = d.objoid and a.attnum = d.objsubid
				where d.objoid = '"productImageGeneration"'::regclass
				""", Integer.class);
		assertThat(commentedColumns).isEqualTo(9);

		// 그룹 3회와 하루 상한이 세는 범위가 다르다는 것을 설명에서 구분한다.
		String tableComment = this.jdbc.queryForObject(
				"select obj_description('\"productImageGeneration\"'::regclass, 'pg_class')", String.class);
		assertThat(tableComment).contains("그룹당 최대 3회(failed와 10분 지난 requested는 세지 않음)")
			.contains("하루 상한은 failed·10분 지난 requested를 포함한 요청 전체를 센다");
		String statusComment = this.jdbc.queryForObject("""
				select col_description('"productImageGeneration"'::regclass, attnum) from pg_attribute
				where attrelid = '"productImageGeneration"'::regclass and attname = 'status'
				""", String.class);
		assertThat(statusComment).contains("그룹 횟수에 넣지 않는다").contains("하루 상한에는 센다");

		String imageTypeComment = this.jdbc.queryForObject("""
				select col_description('"productImage"'::regclass, attnum) from pg_attribute
				where attrelid = '"productImage"'::regclass and attname = 'imageType'
				""", String.class);
		assertThat(imageTypeComment).contains("generated").doesNotContain("Should 구현 시 추가");
	}

	private UUID insertCompany() {
		return this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash")
				values ('가온식품', lpad((floor(random() * 9000000000) + 1000000000)::bigint::text, 10, '0'), 'co_' || replace(gen_random_uuid()::text, '-', ''), 'unused')
				returning id
				""", UUID.class);
	}

	private UUID insertImage(UUID companyId, String imageType) {
		return this.jdbc.queryForObject("""
				insert into "productImage" ("companyId", "imageType", "storageKey", "mimeType", "byteSize")
				values (?, ?, ?, 'image/webp', 100) returning id
				""", UUID.class, companyId, imageType, "product-images/" + UUID.randomUUID() + ".webp");
	}

	private UUID insertGeneration(UUID companyId, String status, UUID imageId) {
		return this.jdbc.queryForObject("""
				insert into "productImageGeneration" ("companyId", "generationGroupId", "inputHash", "aiJobId", status, "productImageId")
				values (?, gen_random_uuid(), 'hash', ?, ?, ?) returning id
				""", UUID.class, companyId, "job-" + UUID.randomUUID(), status, imageId);
	}

}
