package com.naeilmarket.rocket.worldcup.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.random.RandomGenerator;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.shopping.persistence.ShoppingProductCursor;
import com.naeilmarket.rocket.worldcup.dto.ConsumerWorldCupCandidate;
import com.naeilmarket.rocket.worldcup.dto.ConsumerWorldCupDetail;
import com.naeilmarket.rocket.worldcup.dto.ConsumerWorldCupItem;
import com.naeilmarket.rocket.worldcup.dto.ConsumerWorldCupListItem;
import com.naeilmarket.rocket.worldcup.dto.WorldCupCoverProduct;
import com.naeilmarket.rocket.worldcup.persistence.ConsumerWorldCupQuery;
import com.naeilmarket.rocket.worldcup.persistence.ConsumerWorldCupQuery.Row;

/**
 * 소비자 월드컵 참여 가능 목록과 대진 조회(ROC-288, 공통 ADR-070 제안, ADR 2026-11-12-consumer-world-cup-api).
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>진행 중({@code open})인 월드컵만 보여 준다. 닫힌 월드컵은 목록에 없고 상세는 없는 월드컵과 같은 404
 * {@code WORLD_CUP_NOT_FOUND}다(둘을 구분하지 않는다).</li>
 * <li>응답에는 월드컵 이름·소개·후보의 이름·가격·단위·사진만 싣는다. 주최자, 회사명, 브랜드, 상품 유형은 싣지 않는다(BR-003).</li>
 * <li>목록 항목에는 대표 상품 {@code coverProducts} 2개(id·이름·사진)가 붙는다. 저장하지 않고 월드컵 id로 계산해 고정한 후보
 * 2개이고({@link ConsumerWorldCupQuery#findCoverProducts}), 페이지의 월드컵 전체를 쿼리 한 번으로 읽는다(ROC-323).</li>
 * <li>상세는 부를 때마다 후보 순서를 무작위로 섞는다. 앞의 두 후보가 첫 경기다. 후보 상품이 내려가 있어도 8개를 그대로 준다(상품을 내릴 때
 * {@link WorldCupAutoClose}가 그 월드컵을 닫으므로 보통은 생기지 않는 상태다, ROC-299).</li>
 * <li>목록의 정렬·커서·{@code size}는 장보기 목록과 같다: {@code createdAt}·{@code id} 내림차순, base64url keyset 커서
 * ({@link ShoppingProductCursor}의 시각 자리에 createdAt), {@code size} 기본 20(1~100), 마지막 페이지의 {@code nextCursor}는
 * {@code null}.</li>
 * </ul>
 */
@Service
public class ConsumerWorldCupService {

	static final int DEFAULT_PAGE_SIZE = 20;

	static final int MAX_PAGE_SIZE = 100;

	private final ConsumerWorldCupQuery query;

	private final RandomGenerator random;

	ConsumerWorldCupService(ConsumerWorldCupQuery query,
			@Qualifier("worldCupRandom") RandomGenerator random) {
		this.query = query;
		this.random = random;
	}

	/**
	 * 참여할 수 있는(진행 중인) 월드컵 목록. 쿼리 파라미터는 문자열 그대로 받아 여기서 검사한다.
	 * @param cursor 이전 응답의 nextCursor. 비어 있으면 처음부터
	 * @param size 1~100 정수. 비어 있으면 20
	 * @throws BusinessException 틀린 항목을 모두 {@code details.fields}에 담은 400 {@code INVALID_INPUT}
	 */
	@Transactional(readOnly = true)
	public WorldCupPage list(String cursor, String size) {
		List<Map<String, String>> invalid = new ArrayList<>();
		ShoppingProductCursor after = null;
		if (!isBlank(cursor)) {
			after = ShoppingProductCursor.decode(cursor).orElse(null);
			if (after == null) {
				invalid.add(field("cursor", "커서 값이 올바르지 않습니다."));
			}
		}
		int pageSize = DEFAULT_PAGE_SIZE;
		if (!isBlank(size)) {
			Integer parsed = parseInt(size.strip());
			if (parsed == null || parsed < 1 || parsed > MAX_PAGE_SIZE) {
				invalid.add(field("size", "size는 1~" + MAX_PAGE_SIZE + " 사이 정수로 입력해 주세요."));
			}
			else {
				pageSize = parsed;
			}
		}
		if (!invalid.isEmpty()) {
			throw invalidInput(invalid);
		}

		// 한 행 더 읽어 다음 페이지가 있는지 본다.
		List<Row> rows = this.query.findOpenPage(after, pageSize + 1);
		boolean hasNext = rows.size() > pageSize;
		List<Row> page = hasNext ? rows.subList(0, pageSize) : rows;
		// 대표 상품은 이 페이지의 월드컵 전체를 쿼리 한 번으로 읽는다(월드컵마다 읽지 않는다).
		Map<UUID, List<WorldCupCoverProduct>> covers = this.query
			.findCoverProducts(page.stream().map((row) -> row.item().id()).toList());
		List<ConsumerWorldCupListItem> items = page.stream()
			.map((row) -> ConsumerWorldCupListItem.of(row.item(), covers.getOrDefault(row.item().id(), List.of())))
			.toList();
		return new WorldCupPage(items, hasNext ? page.get(page.size() - 1).cursor().encode() : null);
	}

	/**
	 * 월드컵 대진. 후보 8개를 이 호출에서 새로 섞은 순서로 준다.
	 * @param worldCupId 경로의 월드컵 ID 문자열. uuid 8-4-4-4-12 형식이 아니면 400 {@code INVALID_INPUT}(fields
	 * {@code worldCupId})
	 * @throws BusinessException 없거나 닫힌 월드컵이면 404 {@code WORLD_CUP_NOT_FOUND}
	 */
	@Transactional(readOnly = true)
	public ConsumerWorldCupDetail detail(String worldCupId) {
		UUID id = WorldCupIds.requireWorldCupId(worldCupId);
		ConsumerWorldCupItem item = this.query.findOpen(id)
			.orElseThrow(() -> new BusinessException(ErrorCode.WORLD_CUP_NOT_FOUND));
		// 저장소가 준 목록은 바꿀 수 없는 목록일 수 있어 복사본을 섞는다.
		List<ConsumerWorldCupCandidate> candidates = new ArrayList<>(this.query.findCandidates(id));
		Collections.shuffle(candidates, this.random);
		return ConsumerWorldCupDetail.of(item, candidates);
	}

	private static BusinessException invalidInput(List<Map<String, String>> fields) {
		return new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
				Map.of("fields", fields));
	}

	/** int 범위의 10진 정수가 아니면 {@code null}. */
	private static Integer parseInt(String value) {
		try {
			return Integer.parseInt(value);
		}
		catch (NumberFormatException ex) {
			return null;
		}
	}

	private static Map<String, String> field(String name, String reason) {
		return Map.of("field", name, "reason", reason);
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

	public record WorldCupPage(List<ConsumerWorldCupListItem> items, String nextCursor) {
	}

}
