package com.naeilmarket.rocket.migration;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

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
 * ROC-316: V15가 "worldCup"에서 organizerType을 없애고 companyId를 NOT NULL로 바꿀 때 기존 데이터를 어떻게 다루는지 확인한다
 * (저장소 ADR 2026-11-12-world-cup-company-only). 제약 자체는 {@link WorldCupMigrationTests}가 최신 공용 스키마에서 본다.
 *
 * <p>
 * 별도 스키마에 V14까지만 적용하고 V14 모양의 행(organizerType이 있고 companyId가 NULL일 수 있다)을 넣은 뒤 나머지를 적용해 본다
 * (CategoryNaverCodeMigrationTests와 같은 방법).
 *
 * <p>
 * TC 시나리오 없음: ROC-316 — 월드컵 표 정리. 이 클래스는 .feature가 아직 없는 동안의 단위 테스트다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class WorldCupCompanyOnlyMigrationTests {

	private static final String SCHEMA = "world_cup_company_only_v15_test";

	@Autowired
	private DataSource dataSource;

	@Autowired
	private JdbcTemplate jdbc;

	@BeforeEach
	void migrateUpToV14() {
		dropSchema();
		flyway().target("14").load().migrate();
	}

	@AfterEach
	void dropSchema() {
		this.jdbc.execute("drop schema if exists " + SCHEMA + " cascade");
	}

	@Test
	@DisplayName("ROC-316: 월드컵이 모두 기업 월드컵이면 V15가 적용되고 행은 그대로이며 organizerType 컬럼만 없어진다")
	void appliesAndKeepsRowsWhenAllWorldCupsBelongToCompanies() {
		UUID company = insertOldCompany();
		UUID open = insertOldWorldCup(company, false);
		UUID closed = insertOldWorldCup(company, true);

		assertThatCode(() -> flyway().load().migrate()).doesNotThrowAnyException();

		assertThat(appliedVersions()).contains("15");
		assertThat(this.jdbc.queryForList("""
				select id from %s."worldCup" where "companyId" = ? order by "closedAt" nulls first
				""".formatted(SCHEMA), UUID.class, company)).containsExactly(open, closed);
		assertThat(this.jdbc.queryForList("""
				select status from %s."worldCup" where id in (?, ?) order by status
				""".formatted(SCHEMA), String.class, open, closed)).containsExactly("closed", "open");
		assertThat(columns()).doesNotContain("organizerType");
		assertThatThrownBy(() -> this.jdbc.update("""
				insert into %s."worldCup" (title, "companyId") values ('간식 월드컵', null)
				""".formatted(SCHEMA))).isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("null value in column \"companyId\"");
	}

	@Test
	@DisplayName("ROC-316: 월드컵이 없어도 V15가 적용된다")
	void appliesToEmptyTable() {
		assertThatCode(() -> flyway().load().migrate()).doesNotThrowAnyException();

		assertThat(appliedVersions()).contains("15");
		assertThat(columns()).doesNotContain("organizerType");
	}

	@Test
	@DisplayName("ROC-316: 운영진 월드컵(companyId NULL)이 있으면 V15는 그 수를 알리며 실패하고 아무것도 바꾸지 않는다")
	void failsWithoutChangingDataWhenOperatorWorldCupExists() {
		UUID company = insertOldCompany();
		UUID companyCup = insertOldWorldCup(company, false);
		insertOldOperatorWorldCup();
		insertOldOperatorWorldCup();

		assertThatThrownBy(() -> flyway().load().migrate()).hasMessageContaining("V15")
			.hasMessageContaining("operatorWorldCups=2");

		assertThat(appliedVersions()).doesNotContain("15");
		// 행도 컬럼도 그대로다: organizerType 컬럼이 남아 있고 운영진 월드컵 2건과 기업 월드컵이 지워지지 않았다.
		assertThat(columns()).contains("organizerType");
		assertThat(this.jdbc.queryForObject("""
				select count(*) from %s."worldCup" where "companyId" is null
				""".formatted(SCHEMA), Integer.class)).isEqualTo(2);
		assertThat(this.jdbc.queryForObject("""
				select count(*) from %s."worldCup" where id = ?
				""".formatted(SCHEMA), Integer.class, companyCup)).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-316: 운영진 월드컵을 직접 정리한 뒤 다시 마이그레이션하면 V15가 적용된다")
	void appliesAfterOperatorWorldCupsAreCleanedUp() {
		insertOldOperatorWorldCup();
		assertThatThrownBy(() -> flyway().load().migrate()).hasMessageContaining("V15");

		this.jdbc.update("delete from %s.\"worldCup\" where \"companyId\" is null".formatted(SCHEMA));

		assertThatCode(() -> flyway().load().migrate()).doesNotThrowAnyException();
		assertThat(appliedVersions()).contains("15");
	}

	private UUID insertOldCompany() {
		String bizRegNo = String.format("%010d", ThreadLocalRandom.current().nextLong(10_000_000_000L));
		return this.jdbc.queryForObject("""
				insert into %s.company (name, "bizRegNo", "loginId", "passwordHash")
				values ('테스트 기업', ?, ?, 'hash') returning id
				""".formatted(SCHEMA), UUID.class, bizRegNo, "company-" + UUID.randomUUID());
	}

	/** V14 모양의 기업 월드컵. 닫힌 월드컵은 닫은 시각이 있어야 한다(worldCup_closedAt_check). */
	private UUID insertOldWorldCup(UUID companyId, boolean closed) {
		return this.jdbc.queryForObject("""
				insert into %s."worldCup" (title, "organizerType", "companyId", status, "closedAt")
				values ('간식 월드컵', 'company', ?, case when ? then 'closed' else 'open' end, case when ? then now() end)
				returning id
				""".formatted(SCHEMA), UUID.class, companyId, closed, closed);
	}

	/** V14 모양의 운영진 월드컵(organizerType operator, 기업 없음). */
	private UUID insertOldOperatorWorldCup() {
		return this.jdbc.queryForObject("""
				insert into %s."worldCup" (title, "organizerType") values ('운영진 월드컵', 'operator') returning id
				""".formatted(SCHEMA), UUID.class);
	}

	private List<String> columns() {
		return this.jdbc.queryForList("""
				select column_name from information_schema.columns
				where table_schema = ? and table_name = 'worldCup'
				""", String.class, SCHEMA);
	}

	private List<String> appliedVersions() {
		return this.jdbc.queryForList(
				"select version from %s.flyway_schema_history where success".formatted(SCHEMA), String.class);
	}

	private FluentConfiguration flyway() {
		return Flyway.configure().dataSource(this.dataSource).schemas(SCHEMA).locations("classpath:db/migration");
	}

}
