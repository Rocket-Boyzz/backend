package com.naeilmarket.rocket.worldcup.persistence;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 우승 결과를 저장하기 전에 하는 확인 쿼리(ROC-289). 저장 자체는 {@link WorldCupResultRepository}가 한다.
 */
@Repository
public class WorldCupResultQuery {

	private final NamedParameterJdbcTemplate jdbc;

	WorldCupResultQuery(NamedParameterJdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 같은 id의 우승 결과가 이미 저장되어 있는지(월드컵·소비자·우승 상품과 상관없이 id만 본다, 공통 ADR-026). */
	public boolean exists(UUID resultId) {
		return Boolean.TRUE.equals(this.jdbc.queryForObject(
				"select exists (select 1 from \"worldCupResult\" where id = :id)",
				new MapSqlParameterSource("id", resultId), Boolean.class));
	}

	/**
	 * 우승 결과를 저장하기 전에 볼 월드컵 상태와 우승 상품이 그 월드컵의 후보인지를 한 번에 읽는다. 월드컵이 없으면 빈 값이고, 닫혔는지는
	 * 호출한 쪽이 {@link Target#open()}으로 본다. 후보 상품의 진열 상태는 보지 않는다.
	 *
	 * <p>
	 * <b>월드컵 행을 {@code for share}로 잠그고 읽는다.</b> 부르는 쪽 트랜잭션이 끝날 때까지 월드컵을 닫는 조건부 UPDATE
	 * ({@code CompanyWorldCupQuery#close})가 기다리므로, 이 읽기가 "진행 중"이라고 본 월드컵은 저장이 커밋되기 전에는 닫히지 않는다.
	 * 닫는 요청이 먼저 커밋됐다면 이 읽기는 그 커밋을 기다렸다가 닫힌 상태를 읽어 409로 거절한다. 잠그지 않으면 "진행 중"을 읽은 뒤
	 * 닫는 요청이 끼어들어 닫힌 뒤에 결과가 저장될 수 있다. 같은 월드컵에 결과를 저장하는 요청끼리는 공유 잠금이라 서로 기다리지 않는다.
	 * 반드시 트랜잭션 안에서 불러야 한다.
	 */
	public Optional<Target> lockTarget(UUID worldCupId, UUID winnerProductId) {
		return this.jdbc.query("""
				select w.status,
				       exists (select 1 from "worldCupCandidate" c
				               where c."worldCupId" = w.id and c."productId" = :winnerProductId) as "winnerIsCandidate"
				from "worldCup" w where w.id = :worldCupId
				for share of w""",
				new MapSqlParameterSource("worldCupId", worldCupId).addValue("winnerProductId", winnerProductId),
				(rs, rowNum) -> new Target(rs.getString("status"), rs.getBoolean("winnerIsCandidate")))
			.stream()
			.findFirst();
	}

	/** 월드컵 상태({@code open}·{@code closed})와 우승 상품이 그 월드컵의 후보인지. */
	public record Target(String status, boolean winnerIsCandidate) {

		public boolean open() {
			return "open".equals(this.status);
		}

	}

}
