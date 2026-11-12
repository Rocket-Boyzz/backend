package com.naeilmarket.rocket.worldcup.service;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 상품이 내려가면(hidden) 그 상품이 후보인 진행 중 월드컵을 닫는다(ROC-299, 공통 ADR-070 결정 8·9, ADR
 * 2026-11-12-world-cup-auto-close). 상품을 내리는 모든 경로가 상품 상태를 바꾼 같은 트랜잭션 안에서 부른다. 지금 그런 경로는
 * {@code CompanyProductService.hide} 하나다.
 *
 * <p>
 * 닫는 조건은 월드컵 내리기({@code CompanyWorldCupQuery#close})와 같다. 진행 중인 월드컵만 {@code status}와 {@code closedAt}을
 * 함께 바꾸므로(V13 CHECK {@code worldCup_closedAt_check}) 이미 닫힌 월드컵의 닫은 시각은 덮어써지지 않는다. 닫은 시각은 {@code clock_timestamp()}다: 상품의 {@code hiddenAt}과 같은 시계이고 잠금을 기다린 뒤의 실제 닫은 시각이라 {@code hiddenAt}보다 앞서지 않는다(월드컵 내리기의 {@code now()}는 트랜잭션 시작 시각). 모인 우승 결과와 후보
 * 행은 지우지 않는다. 다시 올리는 동작은 없다. 상품을 다시 진열해도 닫힌 월드컵은 닫힌 채다.
 *
 * <p>
 * <b>잠금 순서</b>: 상품 행 → 월드컵 행(id 오름차순)이다. 호출하는 쪽이 상품 행을 먼저 잠그고, 여기서 월드컵 행을 id 순으로 잠근다.
 * 월드컵 행을 잠근 채 상품 행을 잠그는 곳은 없다(결과 저장은 월드컵 행만, 월드컵 등록은 상품 행만 먼저 잠근다). 같은 월드컵에 걸린 두
 * 상품을 동시에 내리는 두 요청이 서로 다른 순서로 월드컵 행을 잡아 교착이 되지 않도록 한 번에 UPDATE하지 않고 id 순으로 잠근 뒤
 * 바꾼다.
 */
@Service
public class WorldCupAutoClose {

	private final NamedParameterJdbcTemplate jdbc;

	WorldCupAutoClose(NamedParameterJdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * 이 상품이 후보인 진행 중 월드컵을 모두 닫는다. 주최자(기업·운영자)와 상관없다. 후보가 아니거나 이미 닫혔으면 아무것도 바꾸지 않는다.
	 * 부르는 쪽 트랜잭션에 합류하며 트랜잭션이 없으면 오류다(내리기가 롤백되면 월드컵 닫기도 함께 롤백되어야 한다).
	 *
	 * <p>
	 * 월드컵 행은 {@code FOR NO KEY UPDATE}로 잠근다. 결과 저장이 월드컵을 {@code FOR SHARE}로 읽으므로
	 * ({@code WorldCupResultQuery#lockTarget}) 저장 중인 월드컵은 저장이 끝나기를 기다렸다가 닫고, 닫는 중인 월드컵에 들어온 저장은 닫기가
	 * 끝나기를 기다렸다가 닫힌 상태를 읽어 409로 거절된다. 잠금이 풀린 뒤 조건({@code status = 'open'})을 다시 보므로 그 사이 다른
	 * 요청이 먼저 닫은 월드컵은 건너뛴다.
	 * @param productId 내려간 상품 ID
	 * @return 이번 호출이 닫은 월드컵 수
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public int closeOpenContaining(UUID productId) {
		// V13 worldCupCandidate_productId_idx로 후보 행을 찾는다. 월드컵 행만 잠그고(of w) 후보 행은 잠그지 않는다.
		List<UUID> worldCupIds = this.jdbc.queryForList("""
				select w.id from "worldCup" w
				where w.status = 'open'
				  and w.id in (select c."worldCupId" from "worldCupCandidate" c where c."productId" = :productId)
				order by w.id
				for no key update of w""", new MapSqlParameterSource("productId", productId), UUID.class);
		if (worldCupIds.isEmpty()) {
			return 0;
		}
		return this.jdbc.update("""
				update "worldCup" set status = 'closed', "closedAt" = clock_timestamp()
				where id in (:ids) and status = 'open'
				""", new MapSqlParameterSource("ids", worldCupIds));
	}

}
