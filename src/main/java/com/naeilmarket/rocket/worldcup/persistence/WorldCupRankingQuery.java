package com.naeilmarket.rocket.worldcup.persistence;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import com.naeilmarket.rocket.productimage.storage.ImageStorage;
import com.naeilmarket.rocket.worldcup.dto.WorldCupRankingProduct;

/**
 * 월드컵 후보별 우승 수를 SQL 한 번으로 집계한다(ROC-290). 후보를 기준으로 우승 결과를 left join하므로 우승이 한 번도 없는 후보도
 * 0으로 나오고, 후보마다 따로 세지 않는다(N+1 없음). 주최자·기업 정보는 응답에 싣지 않는다(BR-003).
 */
@Repository
public class WorldCupRankingQuery {

	private final NamedParameterJdbcTemplate jdbc;

	private final ImageStorage imageStorage;

	WorldCupRankingQuery(NamedParameterJdbcTemplate jdbc, ImageStorage imageStorage) {
		this.jdbc = jdbc;
		this.imageStorage = imageStorage;
	}

	/**
	 * 월드컵의 후보 전부와 후보별 우승 수를 우승 수 내림차순, 같으면 상품 이름 오름차순, 그다음 상품 id 오름차순으로 읽는다.
	 *
	 * <p>
	 * 이름 순은 {@code collate "C"}로 문자 코드 순이다. 데이터베이스의 언어 설정(collation)에 따라 한글·영문·기호의 순서가 달라지면
	 * 환경마다 랭킹 순번이 달라지므로 고정한다. 우승 수는 {@code (worldCupId, winnerProductId)} 인덱스(V13)로 센다. 우승 결과의
	 * 우승 상품은 복합 외래 키로 항상 그 월드컵의 후보라서 모든 결과가 어느 후보의 우승 수에 들어간다. 내려간(hidden) 상품도 후보 행이
	 * 있으면 그대로 읽는다.
	 */
	public List<Row> findRows(UUID worldCupId) {
		return this.jdbc.query("""
				select p.id, p.name, i."storageKey", count(r.id) as "winCount"
				from "worldCupCandidate" c
				join product p on p.id = c."productId"
				join "productImage" i on i.id = p."mainProductImageId"
				left join "worldCupResult" r
				  on r."worldCupId" = c."worldCupId" and r."winnerProductId" = c."productId"
				where c."worldCupId" = :worldCupId
				group by p.id, p.name, i."storageKey"
				order by count(r.id) desc, p.name collate "C" asc, p.id asc""",
				new MapSqlParameterSource("worldCupId", worldCupId),
				(rs, rowNum) -> new Row(new WorldCupRankingProduct(rs.getObject("id", UUID.class), rs.getString("name"),
						this.imageStorage.publicUrl(rs.getString("storageKey"))), rs.getLong("winCount")));
	}

	/** 후보 한 줄: 상품과 그 월드컵에서의 우승 수. */
	public record Row(WorldCupRankingProduct product, long winCount) {
	}

}
