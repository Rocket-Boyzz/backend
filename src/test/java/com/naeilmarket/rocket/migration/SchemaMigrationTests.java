package com.naeilmarket.rocket.migration;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import com.naeilmarket.rocket.TestcontainersConfiguration;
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
 * 빈 PostgreSQL 17에 Flyway V1을 적용한 결과를 확인한다.
 * 테스트끼리 같은 컨테이너를 쓰므로 고유값(닉네임·사업자등록번호 등)은 매번 새로 만들고,
 * 제약 위반이 다음 문장에 영향을 주지 않도록 트랜잭션 없이(문장마다 자동 커밋) 실행한다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class SchemaMigrationTests {

	private static final List<String> EXPECTED_TABLES = List.of(
			"behaviorEvent", "category", "categoryPriceStat", "company", "consumer", "consumerIdentity",
			"operator", "product", "productCheck", "productDraft", "productImage", "productReview",
			"productRevision", "virtualOrder", "virtualOrderItem");

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	@DisplayName("빈 DB에 V1 마이그레이션이 성공으로 적용되고 실패한 이력이 없다")
	void appliesV1ToEmptyDatabase() {
		List<String> appliedVersions = this.jdbc.queryForList(
				"select version from flyway_schema_history where success order by installed_rank", String.class);
		Integer failed = this.jdbc.queryForObject("select count(*) from flyway_schema_history where not success",
				Integer.class);

		assertThat(appliedVersions).startsWith("1");
		assertThat(failed).isZero();
	}

	// Confluence 데이터 스키마 머리말의 "표 15개 · 관계 25개 · 컬럼 121개"와 같아야 한다.
	@Test
	@DisplayName("관계 25개와 컬럼 121개가 데이터 스키마 문서와 같다")
	void matchesDocumentedRelationAndColumnCounts() {
		Integer foreignKeys = this.jdbc.queryForObject("""
				select count(*) from pg_constraint c join pg_namespace n on n.oid = c.connamespace
				where n.nspname = 'public' and c.contype = 'f'
				""", Integer.class);
		Integer columns = this.jdbc.queryForObject("""
				select count(*) from information_schema.columns
				where table_schema = 'public' and table_name <> 'flyway_schema_history'
				""", Integer.class);

		assertThat(foreignKeys).isEqualTo(25);
		assertThat(columns).isEqualTo(121);
	}

	@Test
	@DisplayName("표 15개가 camelCase 이름 그대로 생긴다")
	void createsAllTables() {
		List<String> tables = this.jdbc.queryForList("""
				select table_name from information_schema.tables
				where table_schema = 'public' and table_type = 'BASE TABLE' and table_name <> 'flyway_schema_history'
				order by table_name
				""", String.class);

		assertThat(tables).containsExactlyInAnyOrderElementsOf(EXPECTED_TABLES);
	}

	@Test
	@DisplayName("소비자 연령대는 6구간만 허용한다: '60세 이상'은 저장되고 '50대+'는 거부된다")
	void consumerAgeGroupAllowsSixGroups() {
		assertThatCode(() -> insertConsumer("60세 이상")).doesNotThrowAnyException();

		assertThatThrownBy(() -> insertConsumer("50대+"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("consumer_ageGroup_check");
	}

	@Test
	@DisplayName("행동 이벤트 종류로 cart_add를 저장할 수 있고, 정해지지 않은 종류는 거부된다")
	void behaviorEventAllowsCartAdd() {
		UUID consumerId = insertConsumer("20대");
		int categoryId = insertCategory();
		UUID productId = insertExistingProduct(categoryId);

		assertThatCode(() -> insertBehaviorEvent("cart_add", consumerId, productId, categoryId))
			.doesNotThrowAnyException();

		assertThatThrownBy(() -> insertBehaviorEvent("wishlist_add", consumerId, productId, categoryId))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("behaviorEvent_eventType_check");
	}

	@Test
	@DisplayName("심사 대기(pending)는 등록 건마다 하나만 허용한다")
	void productReviewAllowsOnePendingPerDraft() {
		UUID companyId = insertCompany(randomBizRegNo());
		int categoryId = insertCategory();
		UUID imageId = insertProductImage();
		UUID draftId = this.jdbc.queryForObject("""
				insert into "productDraft" ("companyId", "entryPath", status) values (?, 'direct', 'pending') returning id
				""", UUID.class, companyId);
		UUID revisionId = this.jdbc.queryForObject("""
				insert into "productRevision"
				  ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel", "companyDescription", "mainProductImageId")
				values (?, 1, '테스트 그래놀라바', ?, 3000, '120g', '기업 설명', ?) returning id
				""", UUID.class, draftId, categoryId, imageId);

		insertPendingReview(draftId, revisionId);

		assertThatThrownBy(() -> insertPendingReview(draftId, revisionId))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("productReviewOnePending");
	}

	@Test
	@DisplayName("사업자등록번호는 숫자 10자리만 저장된다")
	void companyBizRegNoMustBeTenDigits() {
		assertThatCode(() -> insertCompany(randomBizRegNo())).doesNotThrowAnyException();

		assertThatThrownBy(() -> insertCompany("123-45-67890"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("company_bizRegNo_check");
		assertThatThrownBy(() -> insertCompany("123456789"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("company_bizRegNo_check");
	}

	private UUID insertConsumer(String ageGroup) {
		return this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender) values (?, ?, '여') returning id
				""", UUID.class, "소비자-" + UUID.randomUUID(), ageGroup);
	}

	private UUID insertCompany(String bizRegNo) {
		return this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash") values ('테스트 기업', ?, ?, 'hash') returning id
				""", UUID.class, bizRegNo, "company-" + UUID.randomUUID());
	}

	private int insertCategory() {
		return this.jdbc.queryForObject("""
				insert into category (depth, name) values (1, ?) returning id
				""", Integer.class, "카테고리-" + UUID.randomUUID());
	}

	private UUID insertProductImage() {
		return this.jdbc.queryForObject("""
				insert into "productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1024) returning id
				""", UUID.class, "images/" + UUID.randomUUID() + ".png");
	}

	private UUID insertExistingProduct(int categoryId) {
		return this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", name, price, "unitLabel", description, "mainProductImageId")
				values ('existing', ?, '기존 상품', 2500, '1개', '소개문', ?) returning id
				""", UUID.class, categoryId, insertProductImage());
	}

	private void insertBehaviorEvent(String eventType, UUID consumerId, UUID productId, int categoryId) {
		this.jdbc.update("""
				insert into "behaviorEvent"
				  (id, "eventType", "consumerId", "productId", "categoryId", "ageGroup", gender, "presentedPrice", "occurredAt")
				values (?, ?, ?, ?, ?, '20대', '여', 2500, now())
				""", UUID.randomUUID(), eventType, consumerId, productId, categoryId);
	}

	private void insertPendingReview(UUID draftId, UUID revisionId) {
		this.jdbc.update("""
				insert into "productReview" ("productDraftId", "productRevisionId") values (?, ?)
				""", draftId, revisionId);
	}

	private static String randomBizRegNo() {
		return String.format("%010d", ThreadLocalRandom.current().nextLong(10_000_000_000L));
	}

}
