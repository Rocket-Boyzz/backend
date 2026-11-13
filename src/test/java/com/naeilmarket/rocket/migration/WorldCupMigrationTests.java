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
 * V13(상품 월드컵 표 3개, ROC-286, 공통 ADR-070)이 만든 "worldCup"·"worldCupCandidate"·"worldCupResult"의 제약을 확인한다.
 * V15(ROC-316)가 주최자 종류 컬럼을 없애고 companyId를 NOT NULL로 바꾼 뒤의 모양을 본다(기존 데이터 처리는
 * {@link WorldCupCompanyOnlyMigrationTests}).
 * 공용 스키마(public)에 최신까지 적용된 상태에서 시작하고, 테스트끼리 같은 컨테이너를 쓰므로 고유값은 매번 새로 만든다.
 * 제약 위반이 다음 문장에 영향을 주지 않도록 트랜잭션 없이(문장마다 자동 커밋) 실행한다.
 * 자동 커밋이라 행이 공용 스키마(public)에 남는다. 월드컵·소비자·기업·상품·카테고리의 고유값(닉네임·사업자등록번호·로그인 ID·네이버 코드·저장 경로)을
 * 매번 UUID나 난수로 만들고 서로 다른 테스트의 행을 읽지 않으므로 다른 테스트와 충돌하지 않는다.
 *
 * <p>
 * TC 시나리오 없음: ROC-286 — 월드컵 표 추가. 이 클래스는 .feature가 아직 없는 동안의 단위 테스트다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class WorldCupMigrationTests {

	private static final int CANDIDATE_COUNT = 8;

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	@DisplayName("ROC-286: V13 마이그레이션(월드컵 표)이 V12 다음에 성공으로 적용된다")
	void appliesV13AfterV12() {
		List<String> appliedVersions = this.jdbc.queryForList(
				"select version from flyway_schema_history where success and version is not null order by installed_rank",
				String.class);

		assertThat(appliedVersions).containsSubsequence("12", "13");
	}

	@Test
	@DisplayName("ROC-316: V15 마이그레이션(월드컵은 기업만)이 V14 다음에 성공으로 적용된다")
	void appliesV15AfterV14() {
		List<String> appliedVersions = this.jdbc.queryForList(
				"select version from flyway_schema_history where success and version is not null order by installed_rank",
				String.class);

		assertThat(appliedVersions).containsSubsequence("13", "14", "15");
	}

	@Test
	@DisplayName("ROC-286: 월드컵은 기업과 함께 저장되고 상태는 open·시각은 DB가 채운다")
	void insertsCompanyWorldCup() {
		UUID companyCup = insertWorldCup();

		assertThat(this.jdbc.queryForObject("""
				select status from "worldCup" where id = ?
				""", String.class, companyCup)).isEqualTo("open");
		assertThat(this.jdbc.queryForObject("""
				select "createdAt" is not null and "closedAt" is null and description is null from "worldCup" where id = ?
				""", Boolean.class, companyCup)).isTrue();
	}

	@Test
	@DisplayName("ROC-316: 월드컵은 companyId가 NOT NULL이고 없는 기업은 외래 키가 거부한다")
	void requiresCompanyId() {
		assertThatThrownBy(() -> this.jdbc.update("""
				insert into "worldCup" (title, "companyId") values ('간식 월드컵', null)
				"""))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("null value in column \"companyId\"");
		assertThatThrownBy(() -> this.jdbc.update("""
				insert into "worldCup" (title) values ('간식 월드컵')
				"""))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("null value in column \"companyId\"");
		UUID cup = insertWorldCup();
		assertThatThrownBy(() -> this.jdbc.update("update \"worldCup\" set \"companyId\" = null where id = ?", cup))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("null value in column \"companyId\"");
		assertThatThrownBy(() -> insertWorldCup(UUID.randomUUID()))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("worldCup_companyId_fkey");
	}

	@Test
	@DisplayName("ROC-316: V15 뒤 월드컵 표에는 주최자 종류 컬럼과 주최자 종류·기업 짝 CHECK가 없다")
	void hasNoOrganizerColumnOrPairCheck() {
		List<String> columns = this.jdbc.queryForList("""
				select column_name from information_schema.columns
				where table_schema = 'public' and table_name = 'worldCup'
				""", String.class);
		List<String> checks = this.jdbc.queryForList("""
				select c.conname from pg_constraint c join pg_namespace n on n.oid = c.connamespace
				where n.nspname = 'public' and c.conrelid = '"worldCup"'::regclass and c.contype = 'c'
				""", String.class);

		assertThat(columns).containsExactlyInAnyOrder("id", "title", "description", "companyId", "status", "createdAt",
				"closedAt");
		assertThat(checks).containsExactlyInAnyOrder("worldCup_title_check", "worldCup_description_check",
				"worldCup_status_check", "worldCup_closedAt_check");
	}

	@Test
	@DisplayName("ROC-286: 상태는 open·closed만, open이면 closedAt이 없고 closed면 closedAt이 있어야 한다")
	void checksStatusAndClosedAt() {
		UUID cup = insertWorldCup();

		// 알 수 없는 상태도 열 CHECK와 (상태, 닫은 시각) 짝 CHECK에 모두 걸리고, 짝 CHECK가 먼저 보고된다.
		assertThatThrownBy(() -> update("set status = 'finished'", cup))
			.isInstanceOf(DataIntegrityViolationException.class)
			.message().containsAnyOf("worldCup_status_check", "worldCup_closedAt_check");
		assertThatThrownBy(() -> update("set \"closedAt\" = now()", cup))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("worldCup_closedAt_check");
		assertThatThrownBy(() -> update("set status = 'closed'", cup))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("worldCup_closedAt_check");
		assertThatCode(() -> update("set status = 'closed', \"closedAt\" = now()", cup)).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("ROC-286: 제목은 1~30자, 설명은 없거나 40자 이하만 저장된다")
	void checksTitleAndDescriptionLength() {
		assertThatCode(() -> insertWorldCup(insertCompany(), "가", null)).doesNotThrowAnyException();
		assertThatCode(() -> insertWorldCup(insertCompany(), "가".repeat(30), "나".repeat(40)))
			.doesNotThrowAnyException();

		assertThatThrownBy(() -> insertWorldCup(insertCompany(), "", null))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("worldCup_title_check");
		assertThatThrownBy(() -> insertWorldCup(insertCompany(), "가".repeat(31), null))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("worldCup_title_check");
		assertThatThrownBy(() -> insertWorldCup(insertCompany(), "제목", "나".repeat(41)))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("worldCup_description_check");
		assertThatThrownBy(() -> this.jdbc.update("""
				insert into "worldCup" (title, "companyId") values (null, ?)
				""", insertCompany()))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("title");
	}

	@Test
	@DisplayName("ROC-286: 후보는 (월드컵, 상품) 한 쌍을 한 번만 저장하고, 없는 월드컵·상품은 거부한다")
	void candidateIsUniquePerWorldCupAndProduct() {
		UUID cup = insertWorldCup();
		UUID product = insertProduct();
		insertCandidate(cup, product);

		assertThatThrownBy(() -> insertCandidate(cup, product))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("worldCupCandidate_pkey");
		assertThatThrownBy(() -> insertCandidate(cup, UUID.randomUUID()))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("worldCupCandidate_productId_fkey");
		assertThatThrownBy(() -> insertCandidate(UUID.randomUUID(), product))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("worldCupCandidate_worldCupId_fkey");
		// 같은 상품이 다른 월드컵의 후보가 되는 것은 허용한다.
		assertThatCode(() -> insertCandidate(insertWorldCup(), product)).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("ROC-286: 후보 8개는 DB가 강제하지 않는다(서비스에서 검사). 8개도 3개도 9개도 저장된다")
	void candidateCountIsNotEnforcedByDatabase() {
		for (int count : new int[] { CANDIDATE_COUNT, 3, 9 }) {
			UUID cup = insertWorldCup();
			for (int i = 0; i < count; i++) {
				insertCandidate(cup, insertProduct());
			}
			assertThat(this.jdbc.queryForObject("""
					select count(*) from "worldCupCandidate" where "worldCupId" = ?
					""", Integer.class, cup)).isEqualTo(count);
		}
	}

	@Test
	@DisplayName("ROC-286: 우승 결과는 id·수신 시각을 DB가 채우고, 같은 id는 한 번만 저장된다")
	void insertsResultOnceById() {
		UUID cup = insertWorldCup();
		UUID winner = insertProduct();
		insertCandidate(cup, winner);
		UUID consumer = insertConsumer();
		UUID resultId = UUID.randomUUID();
		insertResult(resultId, cup, consumer, winner, "20대", "여");

		assertThat(this.jdbc.queryForObject("""
				select "receivedAt" is not null from "worldCupResult" where id = ?
				""", Boolean.class, resultId)).isTrue();
		assertThatThrownBy(() -> insertResult(resultId, cup, consumer, winner, "20대", "여"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("worldCupResult_pkey");
		// 같은 소비자가 같은 월드컵을 다시 해서 다른 id로 남기는 것은 허용한다.
		assertThatCode(() -> insertResult(UUID.randomUUID(), cup, consumer, winner, "20대", "여"))
			.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("ROC-286: 우승 상품이 그 월드컵의 후보가 아니면 거부한다(복합 외래 키)")
	void rejectsWinnerThatIsNotCandidateOfThatWorldCup() {
		UUID cup = insertWorldCup();
		UUID otherCup = insertWorldCup();
		UUID candidate = insertProduct();
		UUID otherCandidate = insertProduct();
		insertCandidate(cup, candidate);
		insertCandidate(otherCup, otherCandidate);
		UUID consumer = insertConsumer();

		// 다른 월드컵의 후보, 어느 월드컵의 후보도 아닌 상품, 없는 월드컵 모두 같은 외래 키에 걸린다.
		assertThatThrownBy(() -> insertResult(UUID.randomUUID(), cup, consumer, otherCandidate, "20대", "여"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("worldCupResult_worldCupId_winnerProductId_fkey");
		assertThatThrownBy(() -> insertResult(UUID.randomUUID(), cup, consumer, insertProduct(), "20대", "여"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("worldCupResult_worldCupId_winnerProductId_fkey");
		assertThatThrownBy(() -> insertResult(UUID.randomUUID(), UUID.randomUUID(), consumer, candidate, "20대", "여"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("worldCupResult_worldCupId_winnerProductId_fkey");
		assertThatCode(() -> insertResult(UUID.randomUUID(), cup, consumer, candidate, "20대", "여"))
			.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("ROC-286: 우승 결과의 소비자는 있어야 하고, 연령대는 5구간·성별은 여·남만 저장된다")
	void checksResultConsumerAgeGroupAndGender() {
		UUID cup = insertWorldCup();
		UUID winner = insertProduct();
		insertCandidate(cup, winner);
		UUID consumer = insertConsumer();

		assertThatCode(() -> insertResult(UUID.randomUUID(), cup, consumer, winner, "50대+", "남"))
			.doesNotThrowAnyException();
		for (String ageGroup : List.of("50대", "60세 이상", "0대", "")) {
			assertThatThrownBy(() -> insertResult(UUID.randomUUID(), cup, consumer, winner, ageGroup, "여"))
				.isInstanceOf(DataIntegrityViolationException.class)
				.hasMessageContaining("worldCupResult_ageGroup_check");
		}
		assertThatThrownBy(() -> insertResult(UUID.randomUUID(), cup, consumer, winner, "20대", "기타"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("worldCupResult_gender_check");
		assertThatThrownBy(() -> insertResult(UUID.randomUUID(), cup, UUID.randomUUID(), winner, "20대", "여"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("worldCupResult_consumerId_fkey");
	}

	@Test
	@DisplayName("ROC-286: 소비자 목록·기업 목록·상품별 월드컵 찾기·랭킹 집계용 인덱스가 있다")
	void createsListAndRankingIndexes() {
		List<String> definitions = this.jdbc.queryForList("""
				select indexdef from pg_indexes
				where schemaname = 'public' and tablename in ('worldCup', 'worldCupCandidate', 'worldCupResult')
				""", String.class);

		assertThat(definitions).anySatisfy((definition) -> assertThat(definition)
			.contains("\"worldCup_status_createdAt_id_idx\"")
			.contains("(status, \"createdAt\" DESC, id DESC)"));
		assertThat(definitions).anySatisfy((definition) -> assertThat(definition)
			.contains("\"worldCup_companyId_createdAt_id_idx\"")
			.contains("(\"companyId\", \"createdAt\" DESC, id DESC)"));
		assertThat(definitions).anySatisfy((definition) -> assertThat(definition)
			.contains("\"worldCupCandidate_productId_idx\"")
			.contains("(\"productId\")"));
		assertThat(definitions).anySatisfy((definition) -> assertThat(definition)
			.contains("\"worldCupResult_worldCupId_winnerProductId_idx\"")
			.contains("(\"worldCupId\", \"winnerProductId\")"));
	}

	private UUID insertWorldCup() {
		return insertWorldCup(insertCompany());
	}

	private UUID insertWorldCup(UUID companyId) {
		return insertWorldCup(companyId, "간식 월드컵", null);
	}

	private UUID insertWorldCup(UUID companyId, String title, String description) {
		return this.jdbc.queryForObject("""
				insert into "worldCup" (title, description, "companyId") values (?, ?, ?) returning id
				""", UUID.class, title, description, companyId);
	}

	private void update(String set, UUID worldCupId) {
		this.jdbc.update("update \"worldCup\" " + set + " where id = ?", worldCupId);
	}

	private void insertCandidate(UUID worldCupId, UUID productId) {
		this.jdbc.update("""
				insert into "worldCupCandidate" ("worldCupId", "productId") values (?, ?)
				""", worldCupId, productId);
	}

	private void insertResult(UUID id, UUID worldCupId, UUID consumerId, UUID winnerProductId, String ageGroup,
			String gender) {
		this.jdbc.update("""
				insert into "worldCupResult"
				  (id, "worldCupId", "consumerId", "winnerProductId", "ageGroup", gender, "occurredAt")
				values (?, ?, ?, ?, ?, ?, now())
				""", id, worldCupId, consumerId, winnerProductId, ageGroup, gender);
	}

	private UUID insertConsumer() {
		return this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender) values (?, '20대', '여') returning id
				""", UUID.class, "소비자-" + UUID.randomUUID());
	}

	private UUID insertCompany() {
		String bizRegNo = String.format("%010d", ThreadLocalRandom.current().nextLong(10_000_000_000L));
		return this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash") values ('테스트 기업', ?, ?, 'hash') returning id
				""", UUID.class, bizRegNo, "company-" + UUID.randomUUID());
	}

	private UUID insertProduct() {
		int categoryId = this.jdbc.queryForObject("""
				insert into category (depth, name, "naverCategoryCode") values (1, ?, 'T-' || gen_random_uuid()) returning id
				""", Integer.class, "카테고리-" + UUID.randomUUID());
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1024) returning id
				""", UUID.class, "images/" + UUID.randomUUID() + ".png");
		return this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", name, price, "unitLabel", description, "mainProductImageId")
				values ('existing', ?, '기존 상품', 2500, '1개', '소개문', ?) returning id
				""", UUID.class, categoryId, imageId);
	}

}
