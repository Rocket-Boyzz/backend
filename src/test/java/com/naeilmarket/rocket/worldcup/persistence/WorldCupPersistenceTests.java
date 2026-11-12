package com.naeilmarket.rocket.worldcup.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.IntStream;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.consumer.entity.AgeGroup;
import com.naeilmarket.rocket.consumer.entity.Gender;
import com.naeilmarket.rocket.worldcup.entity.NewWorldCupResult;
import com.naeilmarket.rocket.worldcup.entity.WorldCup;
import com.naeilmarket.rocket.worldcup.entity.WorldCupCandidate;
import com.naeilmarket.rocket.worldcup.entity.WorldCupCandidateId;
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
 * V13 월드컵 표 3개를 엔티티·저장소로 저장하고 읽는다(ROC-286). 엔티티 매핑이 마이그레이션과 맞는지는 컨텍스트가 뜰 때
 * Hibernate 검사(ddl-auto=validate)도 확인한다. 트랜잭션 없이(호출마다 자동 커밋) 실행해 저장한 값을 새로 읽는다.
 * 자동 커밋이라 행이 공용 스키마(public)에 남는다. 월드컵·소비자·기업·상품·카테고리의 고유값(닉네임·사업자등록번호·로그인 ID·네이버 코드·저장 경로)을
 * 매번 UUID나 난수로 만들고 서로 다른 테스트의 행을 읽지 않으므로 다른 테스트와 충돌하지 않는다.
 *
 * <p>
 * TC 시나리오 없음: ROC-286 — 월드컵 표 추가. 이 클래스는 .feature가 아직 없는 동안의 단위 테스트다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class WorldCupPersistenceTests {

	private static final int CANDIDATE_COUNT = 8;

	private static final Instant OCCURRED_AT = Instant.parse("2026-11-12T01:02:03.456789Z");

	@Autowired
	private WorldCupRepository worldCups;

	@Autowired
	private WorldCupCandidateRepository candidates;

	@Autowired
	private WorldCupResultRepository results;

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	@DisplayName("ROC-286: 기업 월드컵을 저장하면 상태는 open, 만든 시각은 DB가 채우고 닫은 시각은 없다")
	void savesCompanyWorldCupAsOpen() {
		UUID companyId = insertCompany();
		WorldCup saved = this.worldCups.save(WorldCup.byCompany("간식 월드컵", null, companyId));

		WorldCup found = this.worldCups.findById(saved.getId()).orElseThrow();
		assertThat(found.getTitle()).isEqualTo("간식 월드컵");
		assertThat(found.getDescription()).isNull();
		assertThat(found.getCompanyId()).isEqualTo(companyId);
		assertThat(found.getStatus()).isEqualTo("open");
		assertThat(found.getCreatedAt()).isNotNull();
		assertThat(found.getClosedAt()).isNull();
	}

	@Test
	@DisplayName("ROC-316: 기업 ID 없이는 월드컵을 만들 수 없다(월드컵은 기업만 만든다)")
	void requiresCompanyId() {
		assertThatThrownBy(() -> WorldCup.byCompany("간식 월드컵", null, null)).isInstanceOf(NullPointerException.class);
	}

	@Test
	@DisplayName("ROC-286: 기업 월드컵은 기업 ID와 설명을 함께 저장하고, 후보 8개를 (월드컵, 상품) 쌍으로 저장한다")
	void savesCompanyWorldCupWithEightCandidates() {
		UUID companyId = insertCompany();
		WorldCup cup = this.worldCups.save(WorldCup.byCompany("우리 회사 월드컵", "신제품 반응을 봅니다", companyId));
		List<UUID> products = IntStream.range(0, CANDIDATE_COUNT).mapToObj((i) -> insertProduct()).toList();

		this.candidates.saveAll(products.stream().map((product) -> new WorldCupCandidate(cup.getId(), product)).toList());

		WorldCup found = this.worldCups.findById(cup.getId()).orElseThrow();
		assertThat(found.getCompanyId()).isEqualTo(companyId);
		assertThat(found.getDescription()).isEqualTo("신제품 반응을 봅니다");
		assertThat(this.jdbc.queryForList("""
				select "productId" from "worldCupCandidate" where "worldCupId" = ?
				""", UUID.class, cup.getId())).containsExactlyInAnyOrderElementsOf(products);
		assertThat(this.candidates.existsById(new WorldCupCandidateId(cup.getId(), products.get(0)))).isTrue();
		assertThat(this.candidates.existsById(new WorldCupCandidateId(cup.getId(), UUID.randomUUID()))).isFalse();
	}

	@Test
	@DisplayName("ROC-286: 우승 결과는 처음 한 번만 저장되고 같은 id는 처음 값 그대로 둔다")
	void insertsResultOnlyOnceById() {
		UUID cup = insertWorldCup();
		UUID winner = insertProduct();
		insertCandidate(cup, winner);
		UUID consumer = insertConsumer();
		UUID resultId = UUID.randomUUID();

		boolean first = this.results.insertIfAbsent(
				new NewWorldCupResult(resultId, cup, consumer, winner, AgeGroup.TWENTIES, Gender.FEMALE, OCCURRED_AT));
		boolean again = this.results.insertIfAbsent(new NewWorldCupResult(resultId, cup, consumer, winner,
				AgeGroup.FIFTIES_AND_OVER, Gender.MALE, OCCURRED_AT.plusSeconds(60)));

		assertThat(first).isTrue();
		assertThat(again).isFalse();
		assertThat(this.jdbc.queryForObject("select count(*) from \"worldCupResult\" where id = ?", Integer.class,
				resultId)).isEqualTo(1);
		assertThat(this.jdbc.queryForObject("""
				select "ageGroup" || '/' || gender from "worldCupResult" where id = ?
				""", String.class, resultId)).isEqualTo("20대/여");
		assertThat(this.jdbc.queryForObject("""
				select "occurredAt" from "worldCupResult" where id = ?
				""", OffsetDateTime.class, resultId).toInstant()).isEqualTo(OCCURRED_AT);
		assertThat(this.jdbc.queryForObject("""
				select "receivedAt" is not null from "worldCupResult" where id = ?
				""", Boolean.class, resultId)).isTrue();
	}

	@Test
	@DisplayName("ROC-286: 그 월드컵의 후보가 아닌 상품을 우승으로 저장하려 하면 업무 오류가 아니라 DataIntegrityViolationException이다")
	void rejectsWinnerThatIsNotCandidate() {
		UUID cup = insertWorldCup();
		insertCandidate(cup, insertProduct());
		UUID consumer = insertConsumer();
		UUID notCandidate = insertProduct();

		assertThatThrownBy(() -> this.results.insertIfAbsent(new NewWorldCupResult(UUID.randomUUID(), cup, consumer,
				notCandidate, AgeGroup.TWENTIES, Gender.FEMALE, OCCURRED_AT)))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("worldCupResult_worldCupId_winnerProductId_fkey");
	}

	@Test
	@DisplayName("ROC-286: 우승 결과의 occurredAt은 DB 정밀도인 마이크로초까지만 잘라 저장한다")
	void storesOccurredAtTruncatedToMicroseconds() {
		UUID cup = insertWorldCup();
		UUID winner = insertProduct();
		insertCandidate(cup, winner);
		UUID resultId = UUID.randomUUID();

		this.results.insertIfAbsent(new NewWorldCupResult(resultId, cup, insertConsumer(), winner, AgeGroup.TWENTIES,
				Gender.FEMALE, Instant.parse("2026-11-12T01:02:03.123456789Z")));

		// 반올림하면 .123457이 되므로, 잘라서 .123456이 저장되는지 본다.
		assertThat(this.jdbc.queryForObject("""
				select "occurredAt" from "worldCupResult" where id = ?
				""", OffsetDateTime.class, resultId).toInstant()).isEqualTo(Instant.parse("2026-11-12T01:02:03.123456Z"));
	}

	@Test
	@DisplayName("ROC-286: 같은 상품을 두 번 담아 후보를 saveAll해도 오류 없이 1행만 남는다(서비스가 distinct로 8개를 검사해야 하는 근거)")
	void saveAllAbsorbsDuplicateCandidateIntoOneRow() {
		UUID cup = this.worldCups.save(WorldCup.byCompany("간식 월드컵", null, insertCompany())).getId();
		UUID product = insertProduct();

		this.candidates.saveAll(List.of(new WorldCupCandidate(cup, product), new WorldCupCandidate(cup, product)));

		assertThat(this.jdbc.queryForObject("""
				select count(*) from "worldCupCandidate" where "worldCupId" = ?
				""", Integer.class, cup)).isEqualTo(1);
	}

	private UUID insertWorldCup() {
		return this.jdbc.queryForObject("""
				insert into "worldCup" (title, "companyId") values ('간식 월드컵', ?) returning id
				""", UUID.class, insertCompany());
	}

	private void insertCandidate(UUID worldCupId, UUID productId) {
		this.jdbc.update("""
				insert into "worldCupCandidate" ("worldCupId", "productId") values (?, ?)
				""", worldCupId, productId);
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
