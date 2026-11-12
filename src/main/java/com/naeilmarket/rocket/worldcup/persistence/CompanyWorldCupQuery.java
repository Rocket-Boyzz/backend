package com.naeilmarket.rocket.worldcup.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import com.naeilmarket.rocket.shopping.persistence.ShoppingProductCursor;
import com.naeilmarket.rocket.worldcup.dto.CompanyWorldCupItem;

/**
 * 기업 월드컵을 조회 전용으로 읽고 내리는(닫는) 쿼리(ROC-287). 월드컵마다 우승 결과 수(completedCount)를 SQL 한 번에 함께 읽어
 * 월드컵마다 따로 세지 않는다(N+1 없음).
 */
@Repository
public class CompanyWorldCupQuery {

	// 우승 결과 수는 (worldCupId, winnerProductId) 인덱스로 센다(V13).
	private static final String SELECT_ITEM = """
			select w.id, w.title, w.description, w.status, w."createdAt", w."closedAt",
			       (select count(*) from "worldCupResult" r where r."worldCupId" = w.id) as "completedCount"
			from "worldCup" w""";

	private static final RowMapper<CompanyWorldCupItem> ITEM_MAPPER = (rs, rowNum) -> new CompanyWorldCupItem(
			rs.getObject("id", UUID.class), rs.getString("title"), rs.getString("description"), rs.getString("status"),
			instant(rs.getObject("createdAt", OffsetDateTime.class)),
			instant(rs.getObject("closedAt", OffsetDateTime.class)), rs.getLong("completedCount"));

	private final NamedParameterJdbcTemplate jdbc;

	CompanyWorldCupQuery(NamedParameterJdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * 기업의 월드컵(진행 중·닫힘)을 createdAt 내림차순, 같으면 id 내림차순으로 읽는다(keyset, V13 인덱스
	 * {@code worldCup_companyId_createdAt_id_idx}).
	 * @param companyId 토큰의 기업 ID. 다른 기업·운영자의 월드컵은 조건에서 빠진다
	 * @param after 이 위치 다음부터. {@code null}이면 처음부터. 커서의 시각 자리에는 createdAt이 들어 있다
	 * @param limit 최대 행 수
	 */
	public List<CompanyWorldCupItem> findPage(UUID companyId, ShoppingProductCursor after, int limit) {
		StringBuilder sql = new StringBuilder(SELECT_ITEM).append(" where w.\"companyId\" = :companyId");
		MapSqlParameterSource params = new MapSqlParameterSource("companyId", companyId);
		if (after != null) {
			sql.append(" and (w.\"createdAt\", w.id) < (:afterCreatedAt, :afterId)");
			params.addValue("afterCreatedAt", OffsetDateTime.ofInstant(after.listedAt(), ZoneOffset.UTC))
				.addValue("afterId", after.id());
		}
		sql.append(" order by w.\"createdAt\" desc, w.id desc limit :limit");
		params.addValue("limit", limit);
		return this.jdbc.query(sql.toString(), params, ITEM_MAPPER);
	}

	/** 월드컵 하나. 없으면 빈 값. */
	public Optional<CompanyWorldCupItem> find(UUID worldCupId) {
		return this.jdbc
			.query(SELECT_ITEM + " where w.id = :id", new MapSqlParameterSource("id", worldCupId), ITEM_MAPPER)
			.stream()
			.findFirst();
	}

	/**
	 * 월드컵의 주최 기업. 없는 월드컵이면 빈 값이고, 운영자 월드컵이면 값이 {@code null}인 {@link Owner}다.
	 */
	public Optional<Owner> findOwner(UUID worldCupId) {
		return this.jdbc
			.query("select \"companyId\" from \"worldCup\" where id = :id", new MapSqlParameterSource("id", worldCupId),
					(rs, rowNum) -> new Owner(rs.getObject("companyId", UUID.class)))
			.stream()
			.findFirst();
	}

	/**
	 * 진행 중인 월드컵만 닫는다. {@code status}와 {@code closedAt}을 함께 바꾼다(V13 CHECK {@code worldCup_closedAt_check}).
	 * 이미 닫혔으면 아무것도 바꾸지 않아 닫은 시각이 덮어써지지 않는다. 동시에 두 요청이 오면 뒤의 요청은 앞의 요청이 커밋한 뒤 조건을
	 * 다시 보고 0건을 바꾼다.
	 * @return 이번 호출이 닫았으면 {@code true}
	 */
	public boolean close(UUID worldCupId) {
		return this.jdbc.update("""
				update "worldCup" set status = 'closed', "closedAt" = now()
				where id = :id and status = 'open'
				""", new MapSqlParameterSource("id", worldCupId)) > 0;
	}

	private static Instant instant(OffsetDateTime time) {
		return (time != null) ? time.toInstant() : null;
	}

	/** 월드컵의 주최 기업. 운영자 월드컵이면 {@code companyId}가 {@code null}이다. */
	public record Owner(UUID companyId) {
	}

}
