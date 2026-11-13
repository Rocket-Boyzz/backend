package com.naeilmarket.rocket.migration;

import java.util.HashMap;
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
 * V4(연령대 5구간, ROC-165·공통 ADR-027)가 이미 저장된 6구간 값을 옮기는지 확인한다.
 * 공용 스키마(public)는 테스트 시작 때 최신까지 적용돼 있으므로, 별도 스키마에 V2까지만 적용하고
 * 6구간 값 행을 넣은 뒤 나머지 마이그레이션을 적용한다. 각 SQL은 스키마 이름을 붙여 공용 스키마와 섞이지 않게 한다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class AgeGroupMigrationTests {

	private static final String SCHEMA = "age_group_v4_test";

	@Autowired
	private DataSource dataSource;

	@Autowired
	private JdbcTemplate jdbc;

	@BeforeEach
	void migrateUpToV2() {
		dropSchema();
		flyway().target("2").load().migrate();
	}

	@AfterEach
	void dropSchema() {
		this.jdbc.execute("drop schema if exists " + SCHEMA + " cascade");
	}

	@Test
	@DisplayName("ROC-165: V4는 consumer의 '50대'·'60세 이상'을 '50대+'로 옮기고 다른 구간은 그대로 둔다")
	void movesConsumerSixGroupValuesToFiftiesAndOver() {
		UUID fifties = insertConsumer("50대");
		UUID sixtyAndOver = insertConsumer("60세 이상");
		UUID twenties = insertConsumer("20대");

		flyway().load().migrate();

		assertThat(consumerAgeGroups()).containsEntry(fifties, "50대+")
			.containsEntry(sixtyAndOver, "50대+")
			.containsEntry(twenties, "20대");
	}

	@Test
	@DisplayName("ROC-165: V4는 behaviorEvent의 '50대'·'60세 이상'도 '50대+'로 옮기고 다른 구간은 그대로 둔다")
	void movesBehaviorEventSixGroupValuesToFiftiesAndOver() {
		UUID consumerId = insertConsumer("60세 이상");
		int categoryId = insertCategory();
		UUID productId = insertExistingProduct(categoryId);
		UUID fifties = insertBehaviorEvent(consumerId, productId, categoryId, "50대");
		UUID sixtyAndOver = insertBehaviorEvent(consumerId, productId, categoryId, "60세 이상");
		UUID forties = insertBehaviorEvent(consumerId, productId, categoryId, "40대");

		flyway().load().migrate();

		assertThat(eventAgeGroups()).containsEntry(fifties, "50대+")
			.containsEntry(sixtyAndOver, "50대+")
			.containsEntry(forties, "40대");
	}

	@Test
	@DisplayName("ROC-165: V4를 적용하면 그 스키마에서도 '60세 이상'은 거부된다")
	void rejectsSixGroupValueAfterV4() {
		flyway().load().migrate();

		assertThatThrownBy(() -> insertConsumer("60세 이상")).isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("consumer_ageGroup_check");
	}

	private FluentConfiguration flyway() {
		return Flyway.configure().dataSource(this.dataSource).schemas(SCHEMA).locations("classpath:db/migration");
	}

	private Map<UUID, String> consumerAgeGroups() {
		return ageGroups("select id, \"ageGroup\" from %s.consumer".formatted(SCHEMA));
	}

	private Map<UUID, String> eventAgeGroups() {
		return ageGroups("select id, \"ageGroup\" from %s.\"behaviorEvent\"".formatted(SCHEMA));
	}

	private Map<UUID, String> ageGroups(String sql) {
		return this.jdbc.query(sql, (rs) -> {
			Map<UUID, String> rows = new HashMap<>();
			while (rs.next()) {
				rows.put(rs.getObject("id", UUID.class), rs.getString("ageGroup"));
			}
			return rows;
		});
	}

	private UUID insertConsumer(String ageGroup) {
		return this.jdbc.queryForObject("""
				insert into %s.consumer (nickname, "ageGroup", gender) values (?, ?, '여') returning id
				""".formatted(SCHEMA), UUID.class, "소비자-" + UUID.randomUUID(), ageGroup);
	}

	private int insertCategory() {
		return this.jdbc.queryForObject("""
				insert into %s.category (depth, name, "naverCategoryCode") values (1, ?, 'T-' || gen_random_uuid()) returning id
				""".formatted(SCHEMA), Integer.class, "카테고리-" + UUID.randomUUID());
	}

	private UUID insertExistingProduct(int categoryId) {
		UUID imageId = this.jdbc.queryForObject("""
				insert into %s."productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1024) returning id
				""".formatted(SCHEMA), UUID.class, "images/" + UUID.randomUUID() + ".png");
		return this.jdbc.queryForObject("""
				insert into %s.product ("productType", "categoryId", name, price, "unitLabel", description, "mainProductImageId")
				values ('existing', ?, '기존 상품', 2500, '1개', '소개문', ?) returning id
				""".formatted(SCHEMA), UUID.class, categoryId, imageId);
	}

	private UUID insertBehaviorEvent(UUID consumerId, UUID productId, int categoryId, String ageGroup) {
		UUID id = UUID.randomUUID();
		this.jdbc.update("""
				insert into %s."behaviorEvent"
				  (id, "eventType", "consumerId", "productId", "categoryId", "ageGroup", gender, "presentedPrice", "occurredAt")
				values (?, 'product_view', ?, ?, ?, ?, '여', 2500, now())
				""".formatted(SCHEMA), id, consumerId, productId, categoryId, ageGroup);
		return id;
	}

}
