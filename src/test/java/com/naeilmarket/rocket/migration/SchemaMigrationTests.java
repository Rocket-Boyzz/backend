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
 * 빈 PostgreSQL 17에 Flyway 마이그레이션(V1 초기 스키마, V2 멱등 요청 기록, V3 가상 주문 합계 bigint, V4 연령대 5구간,
 * V5 가상 주문 항목 순서, V6 상품 내린 시각)을
 * 적용한 결과를 확인한다.
 * 테스트끼리 같은 컨테이너를 쓰므로 고유값(닉네임·사업자등록번호 등)은 매번 새로 만들고,
 * 제약 위반이 다음 문장에 영향을 주지 않도록 트랜잭션 없이(문장마다 자동 커밋) 실행한다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class SchemaMigrationTests {

	// 데이터 스키마 문서 15개 + idempotencyRecord(V2, ROC-114) + aiInsight(V10, ROC-203) + 월드컵 3개(V13, ROC-286) + productImageGeneration(V16, ROC-303) + priceRating(V17, ROC-314)
	private static final List<String> EXPECTED_TABLES = List.of(
			"aiInsight", "behaviorEvent", "category", "categoryPriceStat", "company", "consumer", "consumerIdentity",
			"idempotencyRecord", "operator", "product", "productCheck", "productDraft", "productImage",
			"priceRating", "productImageGeneration", "productReview", "productRevision", "virtualOrder",
			"virtualOrderItem", "worldCup", "worldCupCandidate", "worldCupResult");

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

	// Confluence 데이터 스키마 머리말의 "표 15개 · 관계 25개 · 컬럼 121개"에 idempotencyRecord(V2, ROC-114)의
	// 컬럼 8개, virtualOrderItem.position(V5, ROC-128) 1개, product.hiddenAt(V6, ROC-178) 1개를 더한 값이다. V7(ROC-172)은
	// productRevision에 keyFeatures를 더하고 companyDescription을 지워 수가 같다. V8(ROC-180)은 category.amountUnit과
	// productRevision·product의 totalAmount·amountUnit 5개를, V9(ROC-123)는 categoryPriceStat.medianPrice 1개를 더한다.
	// 여기까지는 외래 키가 없어 관계 수는 같다. V10(ROC-203)은 aiInsight 표(컬럼 11개)와 외래 키 2개(company·product)를 더한다.
	// 데이터 스키마 문서 갱신 필요(ADR 2026-10-29-product-review-submit-approve, 2026-11-02-virtual-order-lookup,
	// 2026-11-02-product-hidden-at, 2026-11-03-revision-key-features, 2026-11-03-product-total-amount,
	// 2026-11-03-category-price-stats, 2026-11-05-insight-result-reuse). V13(ROC-286)은 월드컵 표 3개(컬럼 8+2+8개)와
	// 외래 키 5개(worldCup→company, worldCupCandidate→worldCup·product, worldCupResult→consumer, 복합 worldCupResult→
	// worldCupCandidate)를 더한다. 월드컵 표 3개도 문서 갱신 필요(ADR 2026-11-12-world-cup-schema). V15(ROC-316)는
	// worldCup의 주최자 종류 컬럼 1개를 없애 월드컵 컬럼이 17개가 된다(외래 키 수는 같다. ADR 2026-11-12-world-cup-company-only).
	// V16(ROC-303)은 productImageGeneration 표(컬럼 9개)와 외래 키 2개(company·productImage)를 더한다(imageType 제약 변경은 수가 같다).
	// V17(ROC-314)은 priceRating 표(컬럼 4개)와 복합 외래 키 1개(priceRating→virtualOrderItem)를 더한다(ADR 2026-11-12-price-rating).
	@Test
	@DisplayName("관계 35개와 컬럼 178개(데이터 스키마 문서 121개 + idempotencyRecord 8개 + virtualOrderItem.position + product.hiddenAt + 전체 중량 5개 + categoryPriceStat.medianPrice + aiInsight 11개 + 월드컵 17개 + productImageGeneration 9개 + priceRating 4개)다")
	void matchesDocumentedRelationAndColumnCounts() {
		Integer foreignKeys = this.jdbc.queryForObject("""
				select count(*) from pg_constraint c join pg_namespace n on n.oid = c.connamespace
				where n.nspname = 'public' and c.contype = 'f'
				""", Integer.class);
		Integer columns = this.jdbc.queryForObject("""
				select count(*) from information_schema.columns
				where table_schema = 'public' and table_name <> 'flyway_schema_history'
				""", Integer.class);

		assertThat(foreignKeys).isEqualTo(25 + 2 + 5 + 2 + 1);
		assertThat(columns).isEqualTo(121 + 8 + 1 + 1 + 5 + 1 + 11 + 17 + 9 + 4);
	}

	@Test
	@DisplayName("표 22개(데이터 스키마 문서 15개 + idempotencyRecord + aiInsight + 월드컵 3개 + productImageGeneration + priceRating)가 camelCase 이름 그대로 생긴다")
	void createsAllTables() {
		List<String> tables = this.jdbc.queryForList("""
				select table_name from information_schema.tables
				where table_schema = 'public' and table_type = 'BASE TABLE' and table_name <> 'flyway_schema_history'
				order by table_name
				""", String.class);

		assertThat(tables).containsExactlyInAnyOrderElementsOf(EXPECTED_TABLES);
	}

	@Test
	@DisplayName("V2 마이그레이션(멱등 요청 기록)이 V1 다음에 성공으로 적용된다")
	void appliesV2AfterV1() {
		List<String> appliedVersions = this.jdbc.queryForList(
				"select version from flyway_schema_history where success and version is not null order by installed_rank",
				String.class);

		assertThat(appliedVersions).containsSubsequence("1", "2");
	}

	@Test
	@DisplayName("ROC-165: V4 마이그레이션(연령대 5구간)이 V3 다음에 성공으로 적용된다")
	void appliesV4AfterV3() {
		List<String> appliedVersions = this.jdbc.queryForList(
				"select version from flyway_schema_history where success and version is not null order by installed_rank",
				String.class);

		assertThat(appliedVersions).containsSubsequence("1", "2", "3", "4");
	}

	@Test
	@DisplayName("ROC-128: V5 마이그레이션(가상 주문 항목 순서)이 V4 다음에 성공으로 적용된다")
	void appliesV5AfterV4() {
		List<String> appliedVersions = this.jdbc.queryForList(
				"select version from flyway_schema_history where success and version is not null order by installed_rank",
				String.class);

		assertThat(appliedVersions).containsSubsequence("1", "2", "3", "4", "5");
	}

	@Test
	@DisplayName("멱등 요청 기록은 같은 계정·종류·키를 한 번만 저장하고, 계정이나 종류가 다르면 같은 키를 저장할 수 있다")
	void idempotencyRecordIsUniquePerAccountTypeAndKey() {
		UUID accountId = UUID.randomUUID();
		String key = "submit-" + UUID.randomUUID();
		insertIdempotencyRecord(accountId, "company", "product_submit", key);

		assertThatThrownBy(() -> insertIdempotencyRecord(accountId, "company", "product_submit", key))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("idempotencyRecord_accountId_requestType_idempotencyKey_key");
		assertThatCode(() -> insertIdempotencyRecord(accountId, "company", "virtual_order", key))
			.doesNotThrowAnyException();
		assertThatCode(() -> insertIdempotencyRecord(UUID.randomUUID(), "company", "product_submit", key))
			.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("멱등 요청 기록의 요청 종류·역할은 정해진 값만, 키는 1~255자만 저장된다")
	void idempotencyRecordChecksValues() {
		assertThatThrownBy(() -> insertIdempotencyRecord(UUID.randomUUID(), "company", "product_update", "k"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("idempotencyRecord_requestType_check");
		assertThatThrownBy(() -> insertIdempotencyRecord(UUID.randomUUID(), "admin", "product_submit", "k"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("idempotencyRecord_accountRole_check");
		assertThatThrownBy(() -> insertIdempotencyRecord(UUID.randomUUID(), "company", "product_submit", ""))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("idempotencyRecord_idempotencyKey_check");
		assertThatThrownBy(
				() -> insertIdempotencyRecord(UUID.randomUUID(), "company", "product_submit", "k".repeat(256)))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("idempotencyRecord_idempotencyKey_check");
		assertThatCode(() -> insertIdempotencyRecord(UUID.randomUUID(), "company", "product_submit", "k".repeat(255)))
			.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("ROC-165: 소비자 연령대는 5구간만 허용한다: '50대+'는 저장되고 6구간 값 '50대'·'60세 이상'은 거부된다")
	void consumerAgeGroupAllowsFiveGroups() {
		assertThatCode(() -> insertConsumer("50대+")).doesNotThrowAnyException();

		assertThatThrownBy(() -> insertConsumer("50대"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("consumer_ageGroup_check");
		assertThatThrownBy(() -> insertConsumer("60세 이상"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("consumer_ageGroup_check");
	}

	@Test
	@DisplayName("ROC-165: 행동 이벤트 연령대도 5구간만 허용한다: '50대+'는 저장되고 '60세 이상'은 거부된다")
	void behaviorEventAgeGroupAllowsFiveGroups() {
		UUID consumerId = insertConsumer("50대+");
		int categoryId = insertCategory();
		UUID productId = insertExistingProduct(categoryId);

		assertThatCode(() -> insertBehaviorEvent("product_view", consumerId, productId, categoryId, "50대+"))
			.doesNotThrowAnyException();

		assertThatThrownBy(() -> insertBehaviorEvent("product_view", consumerId, productId, categoryId, "60세 이상"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("behaviorEvent_ageGroup_check");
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
				  ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel", "keyFeatures", description,
				   "mainProductImageId")
				values (?, 1, '테스트 그래놀라바', ?, 3000, '120g', '간편 조리', '기업 설명', ?) returning id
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
				insert into category (depth, name, "naverCategoryCode") values (1, ?, 'T-' || gen_random_uuid()) returning id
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
		insertBehaviorEvent(eventType, consumerId, productId, categoryId, "20대");
	}

	private void insertBehaviorEvent(String eventType, UUID consumerId, UUID productId, int categoryId,
			String ageGroup) {
		this.jdbc.update("""
				insert into "behaviorEvent"
				  (id, "eventType", "consumerId", "productId", "categoryId", "ageGroup", gender, "presentedPrice", "occurredAt")
				values (?, ?, ?, ?, ?, ?, '여', 2500, now())
				""", UUID.randomUUID(), eventType, consumerId, productId, categoryId, ageGroup);
	}

	private void insertPendingReview(UUID draftId, UUID revisionId) {
		this.jdbc.update("""
				insert into "productReview" ("productDraftId", "productRevisionId") values (?, ?)
				""", draftId, revisionId);
	}

	private void insertIdempotencyRecord(UUID accountId, String accountRole, String requestType, String key) {
		this.jdbc.update("""
				insert into "idempotencyRecord"
				  ("accountId", "accountRole", "requestType", "idempotencyKey", "requestHash", "resourceId")
				values (?, ?, ?, ?, 'hash', ?)
				""", accountId, accountRole, requestType, key, UUID.randomUUID());
	}

	private static String randomBizRegNo() {
		return String.format("%010d", ThreadLocalRandom.current().nextLong(10_000_000_000L));
	}

}
