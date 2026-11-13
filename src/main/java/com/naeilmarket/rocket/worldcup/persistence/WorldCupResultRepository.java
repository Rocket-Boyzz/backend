package com.naeilmarket.rocket.worldcup.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.naeilmarket.rocket.worldcup.entity.NewWorldCupResult;

/**
 * 월드컵 우승 결과 {@code "worldCupResult"}의 PostgreSQL 저장소(ROC-286, 공통 ADR-070).
 *
 * <p>
 * 행동 이벤트처럼 추가만 하고 고치지 않는다. 같은 {@code id}가 이미 있으면 내용을 비교하지 않고 건너뛰어 처음 값을 그대로
 * 두며, 같은 id가 동시에 들어와도 한 번만 저장된다. 우승 상품이 그 월드컵의 후보가 아니거나 소비자가 없으면 업무 오류가 아니라
 * {@link org.springframework.dao.DataIntegrityViolationException}이 나므로 부르는 쪽이 먼저 확인한다. 랭킹 집계는 API
 * 작업(ROC-288)에서 더한다.
 */
@Component
public class WorldCupResultRepository {

	private final JdbcTemplate jdbc;

	public WorldCupResultRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * 결과를 저장한다. 같은 id의 행이 있으면 아무것도 하지 않는다.
	 * @return 새로 넣었으면 {@code true}, 같은 id가 이미 있어 건너뛰었으면 {@code false}
	 */
	public boolean insertIfAbsent(NewWorldCupResult result) {
		// occurredAt은 드라이버·DB가 반올림하지 않게 서버가 먼저 timestamptz 정밀도(마이크로초)로 자른다.
		Instant occurredAt = result.occurredAt().truncatedTo(ChronoUnit.MICROS);
		int inserted = this.jdbc.update("insert into \"worldCupResult\" (id, \"worldCupId\", \"consumerId\", "
				+ "\"winnerProductId\", \"ageGroup\", gender, \"occurredAt\") values (?, ?, ?, ?, ?, ?, ?) "
				+ "on conflict (id) do nothing", result.id(), result.worldCupId(), result.consumerId(),
				result.winnerProductId(), result.ageGroup().label(), result.gender().label(),
				OffsetDateTime.ofInstant(occurredAt, ZoneOffset.UTC));
		return inserted > 0;
	}

}
