package com.naeilmarket.rocket.worldcup.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import com.naeilmarket.rocket.productimage.storage.ImageStorage;
import com.naeilmarket.rocket.shopping.persistence.ShoppingProductCursor;
import com.naeilmarket.rocket.worldcup.dto.ConsumerWorldCupCandidate;
import com.naeilmarket.rocket.worldcup.dto.ConsumerWorldCupItem;
import com.naeilmarket.rocket.worldcup.dto.WorldCupCoverProduct;

/**
 * 소비자에게 보이는 월드컵을 조회 전용으로 읽는다(ROC-288). 진행 중({@code status = 'open'})인 월드컵만 읽고, 주최자·기업 정보는
 * 읽지도 않는다(BR-003).
 */
@Repository
public class ConsumerWorldCupQuery {

	/** 목록 항목에 싣는 대표 상품 수(ROC-323). */
	static final int COVER_PRODUCT_COUNT = 2;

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
	 * 월드컵마다 대표 상품 {@value #COVER_PRODUCT_COUNT}개를 한 번의 쿼리로 읽는다(ROC-323). 쿼리 수는 월드컵 수와 무관하다.
	 *
	 * <p>
	 * 저장하지 않고 계산한다: 후보 중 {@code md5(월드컵 id 문자열 || 상품 id 문자열)} 오름차순 앞 2개, 같으면 상품 id 순이다. 같은
	 * 월드컵은 항상 같은 2개를 같은 순서로 받고, 후보가 같아도 월드컵 id가 다르면 조합이 달라진다. md5는 보안 목적이 아니라 월드컵 id를
	 * 시드로 한 결정적 섞기로만 쓴다. 해시 문자열은 {@code collate "C"}(문자 코드 순)로 정렬해 데이터베이스의 언어 설정에 따라 순서가
	 * 달라지지 않게 한다. 대진과 같이 상품이 내려가(hidden) 있어도 후보 행이 있으면 후보로 센다.
	 * @param worldCupIds 목록 한 페이지의 월드컵 id. 비어 있으면 쿼리 없이 빈 맵
	 * @return 월드컵 id → 대표 상품(고정 순서). 후보가 없는 월드컵은 키가 없다
	 */
	public Map<UUID, List<WorldCupCoverProduct>> findCoverProducts(Collection<UUID> worldCupIds) {
		if (worldCupIds.isEmpty()) {
			return Map.of();
		}
		Map<UUID, List<WorldCupCoverProduct>> covers = new HashMap<>();
		this.jdbc.query("""
				select ranked."worldCupId", ranked.id, ranked.name, ranked."storageKey"
				from (
				  select c."worldCupId", p.id, p.name, i."storageKey",
				    row_number() over (
				      partition by c."worldCupId"
				      order by md5(c."worldCupId"::text || p.id::text) collate "C", p.id) as rank
				  from "worldCupCandidate" c
				  join product p on p.id = c."productId"
				  join "productImage" i on i.id = p."mainProductImageId"
				  where c."worldCupId" in (:worldCupIds)
				) ranked
				where ranked.rank <= :coverCount
				order by ranked."worldCupId", ranked.rank""",
				new MapSqlParameterSource("worldCupIds", worldCupIds).addValue("coverCount", COVER_PRODUCT_COUNT),
				(RowCallbackHandler) (rs) -> covers
					.computeIfAbsent(rs.getObject("worldCupId", UUID.class), (id) -> new ArrayList<>())
					.add(new WorldCupCoverProduct(rs.getObject("id", UUID.class), rs.getString("name"),
							this.imageStorage.publicUrl(rs.getString("storageKey")))));
		return covers;
	}

	/**
	 * 월드컵의 후보 상품을 상품 id 순으로 읽는다(섞기 전의 고정된 순서). 상품이 내려가(hidden) 있어도 후보 행이 있으면 그대로 읽는다 —
	 * 한 대진은 항상 8개여야 한다. 상품을 내릴 때 그 상품이 든 월드컵을 닫는 것은 {@code WorldCupAutoClose}(ROC-299)가 하므로 열린
	 * 월드컵에 내려간 상품이 있는 일은 보통 없다.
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

	/** 목록 항목과 커서를 만들 생성 시각. 생성 시각은 응답에 넣지 않는다. */
	public record Row(ConsumerWorldCupItem item, Instant createdAt) {

		public ShoppingProductCursor cursor() {
			return new ShoppingProductCursor(this.createdAt, this.item.id());
		}

	}

}
