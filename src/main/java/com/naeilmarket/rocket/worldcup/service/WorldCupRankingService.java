package com.naeilmarket.rocket.worldcup.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.worldcup.dto.WorldCupRankingItem;
import com.naeilmarket.rocket.worldcup.dto.WorldCupRankingResponse;
import com.naeilmarket.rocket.worldcup.persistence.CompanyWorldCupQuery;
import com.naeilmarket.rocket.worldcup.persistence.CompanyWorldCupQuery.Owner;
import com.naeilmarket.rocket.worldcup.persistence.WorldCupRankingQuery;
import com.naeilmarket.rocket.worldcup.persistence.WorldCupRankingQuery.Row;

/**
 * 월드컵 우승 랭킹(ROC-290, 공통 ADR-070 결정 12·13, ADR 2026-11-12-world-cup-ranking-api). 소비자와 기업이 같은 모양의 응답을 받는다.
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>닫힌(closed) 월드컵도 랭킹을 볼 수 있다. 없는 월드컵만 404 {@code WORLD_CUP_NOT_FOUND}다(소비자 대진 조회와 달리 닫힌 월드컵을
 * 숨기지 않는다).</li>
 * <li>기업은 자사 월드컵만 본다. 확인 순서는 기업 상태(401·정지 403) → 형식 400 → 없음 404 → 소유 403
 * {@code FORBIDDEN_COMPANY}이고, 소유를 확인하기 전에는 랭킹을 읽지 않는다. 운영자 월드컵과 다른 기업의 월드컵은 같은 403이다.</li>
 * <li>{@code winRate}는 서버가 계산한다({@link #winRate}). 대시보드 지표·AI 인사이트 입력에는 넣지 않는다(BR-012).</li>
 * </ul>
 */
@Service
public class WorldCupRankingService {

	private static final int RATE_SCALE = 1;

	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	private final ActiveCompanyGuard guard;

	private final CompanyWorldCupQuery owners;

	private final WorldCupRankingQuery query;

	WorldCupRankingService(ActiveCompanyGuard guard, CompanyWorldCupQuery owners, WorldCupRankingQuery query) {
		this.guard = guard;
		this.owners = owners;
		this.query = query;
	}

	/**
	 * 소비자가 보는 랭킹. 역할(소비자 전용)은 경로 규칙이 거른다.
	 * @param worldCupId 경로의 월드컵 ID 문자열. 형식 오류를 알리려고 문자열로 받는다
	 * @throws BusinessException 400 {@code INVALID_INPUT}(fields {@code worldCupId}), 404 {@code WORLD_CUP_NOT_FOUND}
	 */
	@Transactional(readOnly = true)
	public WorldCupRankingResponse forConsumer(String worldCupId) {
		UUID id = WorldCupIds.requireWorldCupId(worldCupId);
		requireExists(id);
		return ranking(id);
	}

	/**
	 * 기업이 자사 월드컵의 랭킹을 본다. 정지 기업도 조회 API의 선례대로 막는다(내리기만 정지 기업에 열려 있다).
	 * @throws BusinessException 401 {@code UNAUTHORIZED}, 403 {@code FORBIDDEN}, 403 {@code ACCOUNT_SUSPENDED}, 400
	 * {@code INVALID_INPUT}, 404 {@code WORLD_CUP_NOT_FOUND}, 403 {@code FORBIDDEN_COMPANY}
	 */
	@Transactional(readOnly = true)
	public WorldCupRankingResponse forCompany(AuthenticatedAccount account, String worldCupId) {
		this.guard.requireActive(account);
		UUID id = WorldCupIds.requireWorldCupId(worldCupId);
		Owner owner = requireExists(id);
		// 랭킹을 읽기 전에 소유를 확인한다. 운영자 월드컵(companyId null)과 다른 기업의 월드컵은 거부한다.
		Ownership.requireOwnedBy(account, owner.companyId());
		return ranking(id);
	}

	private Owner requireExists(UUID id) {
		return this.owners.findOwner(id).orElseThrow(() -> new BusinessException(ErrorCode.WORLD_CUP_NOT_FOUND));
	}

	private WorldCupRankingResponse ranking(UUID id) {
		List<Row> rows = this.query.findRows(id);
		// 모든 우승 결과는 후보의 우승으로 들어가므로 우승 수의 합이 우승 결과 행 수다.
		long completedCount = rows.stream().mapToLong(Row::winCount).sum();
		List<WorldCupRankingItem> items = new ArrayList<>(rows.size());
		for (int i = 0; i < rows.size(); i++) {
			Row row = rows.get(i);
			items.add(new WorldCupRankingItem(i + 1, row.product(), row.winCount(),
					winRate(row.winCount(), completedCount)));
		}
		return new WorldCupRankingResponse(completedCount, items);
	}

	/**
	 * 우승 비율(%). {@code winCount ÷ completedCount × 100}을 소수 첫째 자리까지 한 번만 {@code HALF_UP}으로 반올림한다. 우승
	 * 결과가 없으면(0으로 나누지 않고) 0.0이다. 소수 자리를 항상 한 자리로 고정해 JSON에 {@code 0.0}·{@code 100.0}으로 나간다.
	 */
	static BigDecimal winRate(long winCount, long completedCount) {
		if (completedCount == 0) {
			return BigDecimal.ZERO.setScale(RATE_SCALE);
		}
		return BigDecimal.valueOf(winCount)
			.multiply(HUNDRED)
			.divide(BigDecimal.valueOf(completedCount), RATE_SCALE, RoundingMode.HALF_UP);
	}

}
