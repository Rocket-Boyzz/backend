package com.naeilmarket.rocket.migration;

import java.util.List;
import java.util.UUID;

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
 * V14(멱등 요청 종류에 기업 월드컵 등록 추가, ROC-287)가 바꾼 {@code "idempotencyRecord"."requestType"} CHECK를 확인한다.
 * 공용 스키마(public)에 최신까지 적용된 상태에서 시작하고, 트랜잭션 없이(문장마다 자동 커밋) 실행한다. 계정 ID를 매번 새로 만들어
 * 다른 테스트의 행과 겹치지 않는다.
 *
 * <p>
 * TC 시나리오 없음: ROC-287 — 기업 월드컵 API. 이 클래스는 .feature가 아직 없는 동안의 단위 테스트다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class IdempotencyWorldCupCreateMigrationTests {

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	@DisplayName("ROC-287: V14 마이그레이션(멱등 요청 종류 추가)이 V13 다음에 성공으로 적용된다")
	void appliesV14AfterV13() {
		List<String> appliedVersions = this.jdbc.queryForList(
				"select version from flyway_schema_history where success and version is not null order by installed_rank",
				String.class);

		assertThat(appliedVersions).containsSubsequence("13", "14");
	}

	@Test
	@DisplayName("ROC-287: 요청 종류에 world_cup_create가 더해지고 기존 product_submit·virtual_order도 그대로 저장된다")
	void acceptsWorldCupCreateAndKeepsExistingTypes() {
		for (String type : List.of("product_submit", "virtual_order", "world_cup_create")) {
			assertThatCode(() -> insert(type)).as(type).doesNotThrowAnyException();
		}
	}

	@Test
	@DisplayName("ROC-287: 그 밖의 요청 종류는 여전히 거부하고 CHECK 이름은 그대로다")
	void rejectsOtherTypes() {
		assertThatThrownBy(() -> insert("world_cup_close")).isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("idempotencyRecord_requestType_check");
		assertThatThrownBy(() -> insert("")).isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("idempotencyRecord_requestType_check");
	}

	private void insert(String requestType) {
		this.jdbc.update("""
				insert into "idempotencyRecord"
				  ("accountId", "accountRole", "requestType", "idempotencyKey", "requestHash", "resourceId")
				values (?, 'company', ?, 'k', 'hash', ?)
				""", UUID.randomUUID(), requestType, UUID.randomUUID());
	}

}
