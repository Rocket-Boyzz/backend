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

import com.naeilmarket.rocket.productimage.storage.ImageStorage;
import com.naeilmarket.rocket.shopping.persistence.ShoppingProductCursor;
import com.naeilmarket.rocket.worldcup.dto.ConsumerWorldCupCandidate;
import com.naeilmarket.rocket.worldcup.dto.ConsumerWorldCupItem;

/**
 * 소비자에게 보이는 월드컵을 조회 전용으로 읽는다(ROC-288). 진행 중({@code status = 'open'})인 월드컵만 읽고, 주최자·기업 정보는
 * 읽지도 않는다(BR-003).
 */
@Repository
public class ConsumerWorldCupQuery {

	private static final RowMapper<ConsumerWorldCupItem> ITEM_MAPPER = (rs, rowNum) -> ConsumerWorldCupItem
		.of(rs.getObject("id", UUID.class), rs.getString("title"), rs.getString("description"));

	private final NamedParameterJdbcTemplate jdbc;

	private final ImageStorage imageStorage;

	ConsumerWorldCupQuery(NamedParameterJdbcTemplate jdbc, ImageStorage imageStorage) {
		this.jdbc = jdbc;
		this.imageStorage = imageStorage;
	}

	/**
	 * 진행 중인 월드컵을 createdAt 내림차순, 같으면 id 내림차순으로 읽는다(keyset, V13 인덱스
	 * {@code worldCup_status_createdAt_id_idx}).
	 * @param after 이 위치 다음부터. {@code null}이면 처음부터. 커서의 시각 자리에는 createdAt이 들어 있다
	 * @param limit 최대 행 수
	 */
	public List<Row> findOpenPage(ShoppingProductCursor after, int limit) {
		StringBuilder sql = new StringBuilder("""
				select id, title, description, "createdAt" from "worldCup" where status = 'open'""");
		MapSqlParameterSource params = new MapSqlParameterSource();
		if (after != null) {
			sql.append(" and (\"createdAt\", id) < (:afterCreatedAt, :afterId)");
			params.addValue("afterCreatedAt", OffsetDateTime.ofInstant(after.listedAt(), ZoneOffset.UTC))
				.addValue("afterId", after.id());
		}
		sql.append(" order by \"createdAt\" desc, id desc limit :limit");
		params.addValue("limit", limit);
		return this.jdbc.query(sql.toString(), params, (rs, rowNum) -> new Row(ITEM_MAPPER.mapRow(rs, rowNum),
				rs.getObject("createdAt", OffsetDateTime.class).toInstant()));
	}

	/** 진행 중인 월드컵 하나. 없거나 닫혔으면 빈 값(둘을 구분하지 않는다). */
	public Optional<ConsumerWorldCupItem> findOpen(UUID worldCupId) {
		return this.jdbc
			.query("select id, title, description from \"worldCup\" where id = :id and status = 'open'",
					new MapSqlParameterSource("id", worldCupId), ITEM_MAPPER)
			.stream()
			.findFirst();
	}

	/**
	 * 월드컵의 후보 상품을 상품 id 순으로 읽는다(섞기 전의 고정된 순서). 상품이 내려가(hidden) 있어도 후보 행이 있으면 그대로 읽는다 —
	 * 한 대진은 항상 8개여야 하고, 내려간 상품이 든 월드컵을 닫는 것은 ROC-299가 한다.
	 */
	public List<ConsumerWorldCupCandidate> findCandidates(UUID worldCupId) {
		return this.jdbc.query("""
				select p.id, p.name, p.price, p."unitLabel", i."storageKey"
				from "worldCupCandidate" c
				join product p on p.id = c."productId"
				join "productImage" i on i.id = p."mainProductImageId"
				where c."worldCupId" = :worldCupId
				order by p.id""", new MapSqlParameterSource("worldCupId", worldCupId),
				(rs, rowNum) -> new ConsumerWorldCupCandidate(rs.getObject("id", UUID.class), rs.getString("name"),
						rs.getInt("price"), rs.getString("unitLabel"),
						this.imageStorage.publicUrl(rs.getString("storageKey"))));
	}

	/** 같은 id의 우승 결과가 이미 저장되어 있는지(월드컵·소비자·우승 상품과 상관없이 id만 본다, 공통 ADR-026). */
	public boolean resultExists(UUID resultId) {
		return Boolean.TRUE.equals(this.jdbc.queryForObject(
				"select exists (select 1 from \"worldCupResult\" where id = :id)",
				new MapSqlParameterSource("id", resultId), Boolean.class));
	}

	/**
	 * 우승 결과를 저장하기 전에 볼 월드컵 상태와 우승 상품이 그 월드컵의 후보인지를 한 번에 읽는다(ROC-289). 월드컵이 없으면 빈 값이고,
	 * 닫혔는지는 호출한 쪽이 {@link ResultTarget#open()}으로 본다. 후보 상품의 진열 상태는 보지 않는다.
	 */
	public Optional<ResultTarget> findResultTarget(UUID worldCupId, UUID winnerProductId) {
		return this.jdbc.query("""
				select w.status,
				       exists (select 1 from "worldCupCandidate" c
				               where c."worldCupId" = w.id and c."productId" = :winnerProductId) as "winnerIsCandidate"
				from "worldCup" w where w.id = :worldCupId""",
				new MapSqlParameterSource("worldCupId", worldCupId).addValue("winnerProductId", winnerProductId),
				(rs, rowNum) -> new ResultTarget(rs.getString("status"), rs.getBoolean("winnerIsCandidate")))
			.stream()
			.findFirst();
	}

	/**
	 * 월드컵 상태({@code open}·{@code closed})와 우승 상품이 그 월드컵의 후보인지.
	 */
	public record ResultTarget(String status, boolean winnerIsCandidate) {

		public boolean open() {
			return "open".equals(this.status);
		}

	}

	/** 목록 항목과 커서를 만들 생성 시각. 생성 시각은 응답에 넣지 않는다. */
	public record Row(ConsumerWorldCupItem item, Instant createdAt) {

		public ShoppingProductCursor cursor() {
			return new ShoppingProductCursor(this.createdAt, this.item.id());
		}

	}

}
