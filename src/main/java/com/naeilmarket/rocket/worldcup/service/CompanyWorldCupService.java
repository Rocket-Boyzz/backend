package com.naeilmarket.rocket.worldcup.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import tools.jackson.databind.JsonNode;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService.Outcome;
import com.naeilmarket.rocket.common.idempotency.IdempotentRequestType;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.shopping.persistence.ShoppingProductCursor;
import com.naeilmarket.rocket.worldcup.dto.CompanyWorldCupItem;
import com.naeilmarket.rocket.worldcup.entity.WorldCup;
import com.naeilmarket.rocket.worldcup.entity.WorldCupCandidate;
import com.naeilmarket.rocket.worldcup.persistence.CompanyWorldCupQuery;
import com.naeilmarket.rocket.worldcup.persistence.CompanyWorldCupQuery.Owner;
import com.naeilmarket.rocket.worldcup.persistence.WorldCupCandidateRepository;
import com.naeilmarket.rocket.worldcup.persistence.WorldCupProductQuery;
import com.naeilmarket.rocket.worldcup.persistence.WorldCupProductQuery.ProductRow;
import com.naeilmarket.rocket.worldcup.persistence.WorldCupRepository;

/**
 * 기업 월드컵 등록·내 월드컵 목록·내리기(ROC-287, 공통 ADR-070 제안, ADR 2026-11-12-company-world-cup-api).
 *
 * <p>
 * 등록·목록은 {@link ActiveCompanyGuard}를 먼저 거친다(기업 아님 403 → 기업 계정 없음 401 → 정지 기업 403). 내리기는 정지 기업도
 * 할 수 있어 소유만 확인한다. 기업은 토큰의 계정 ID로만 정하고 URL·본문에 기업 ID를 받지 않는다.
 *
 * <p>
 * <b>등록</b>: 월드컵은 만들자마자 진행 중({@code open})이고 주최자는 토큰의 기업이다. 확인 순서는 기업 상태 → 헤더(400) → 같은 키 재생(다른
 * 요청이면 409) → 형식({@code INVALID_INPUT}) → 후보 개수({@code WORLD_CUP_CANDIDATE_COUNT}) → 후보 규칙
 * ({@code INVALID_WORLD_CUP_CANDIDATE}: 중복 → 쓸 수 없는 상품 → 자사 테스트 상품 없음)다. 본문·후보 검사는
 * {@link IdempotencyService#execute} 안에서 한다. 그래서 같은 키 재요청은 그 사이에 후보 상품이 내려가도 처음 응답을 재생하고, 업무
 * 오류로 실패하면 멱등 기록도 함께 롤백되어 같은 키로 고친 본문을 다시 보낼 수 있다. 후보는 중복이 없음을 확인한 뒤 저장한다
 * (후보 복합 키는 {@code saveAll}이 같은 키를 병합해 오류 없이 1행으로 줄이기 때문이다, ROC-286 ADR (d)).
 *
 * <p>
 * <b>내리기</b>: 없는 월드컵 404 → 다른 기업·운영자의 월드컵 403 {@code FORBIDDEN_COMPANY}(내용은 응답에 싣지 않는다) 순서다. 진행 중일 때만
 * {@code status}·{@code closedAt}을 함께 조건부로 바꿔({@link CompanyWorldCupQuery#close}) 이미 닫힌 월드컵의 닫은 시각을 덮어쓰지 않는다.
 * 이미 닫혀 있으면 아무것도 바꾸지 않고 200이다.
 */
@Service
public class CompanyWorldCupService {

	static final int DEFAULT_PAGE_SIZE = 20;

	static final int MAX_PAGE_SIZE = 100;

	/** {@code INVALID_WORLD_CUP_CANDIDATE}의 {@code details} 키. */
	static final String REASON_DETAIL = "reason";

	static final String PRODUCT_IDS_DETAIL = "productIds";

	/** 같은 상품이 두 번 이상 들어 있다. details.productIds는 겹친 상품이다. */
	static final String REASON_DUPLICATE = "DUPLICATE_PRODUCT";

	/** 없거나 진열 중이 아니거나 다른 기업의 테스트 상품이다(서로 구분하지 않는다). details.productIds는 그 상품들이다. */
	static final String REASON_NOT_AVAILABLE = "PRODUCT_NOT_AVAILABLE";

	/** 후보에 자사 테스트 상품이 하나도 없다. */
	static final String REASON_NO_OWN_PRODUCT = "NO_OWN_TEST_PRODUCT";

	private final ActiveCompanyGuard guard;

	private final CompanyWorldCupQuery query;

	private final WorldCupProductQuery products;

	private final WorldCupRepository worldCups;

	private final WorldCupCandidateRepository candidates;

	private final IdempotencyService idempotency;

	CompanyWorldCupService(ActiveCompanyGuard guard, CompanyWorldCupQuery query, WorldCupProductQuery products,
			WorldCupRepository worldCups, WorldCupCandidateRepository candidates, IdempotencyService idempotency) {
		this.guard = guard;
		this.query = query;
		this.products = products;
		this.worldCups = worldCups;
		this.candidates = candidates;
		this.idempotency = idempotency;
	}

	/**
	 * 월드컵을 만들고 만든 월드컵을 돌려준다. 같은 키의 재요청이면 처음 만든 월드컵을 처음 응답과 같은 모양으로 돌려준다.
	 * @param body 요청 본문 JSON({@code title}, {@code description}?, {@code productIds}). 없으면 {@code null}
	 * @param idempotencyKeyHeader {@link IdempotencyService#header}. 기업 상태 확인 뒤에 읽는다
	 * @throws BusinessException 401 {@code UNAUTHORIZED}, 403 {@code FORBIDDEN}, 403 {@code ACCOUNT_SUSPENDED}, 400
	 * {@code INVALID_INPUT}(헤더 fields {@code Idempotency-Key} 또는 본문), 409 {@code CONFLICT}(같은 키로 다른 요청), 400
	 * {@code WORLD_CUP_CANDIDATE_COUNT}, 400 {@code INVALID_WORLD_CUP_CANDIDATE}
	 */
	@Transactional
	public CompanyWorldCupItem create(AuthenticatedAccount account, JsonNode body,
			Supplier<String> idempotencyKeyHeader) {
		UUID companyId = this.guard.requireActive(account);
		String key = IdempotencyService.requireKey(idempotencyKeyHeader);
		Outcome outcome = this.idempotency.execute(account, IdempotentRequestType.WORLD_CUP_CREATE, key,
				WorldCupCreateRequest.hash(body), () -> createWorldCup(companyId, body));
		// 새로 만든 월드컵도 재생과 같은 경로로 읽는다. 재생은 그 사이 닫혔거나 결과가 쌓였어도 만든 직후의 응답으로 만든다.
		return this.query.find(outcome.resourceId())
			.orElseThrow(() -> new IllegalStateException("world cup of idempotency record not found"))
			.asJustCreated();
	}

	/**
	 * 본문·후보를 검사하고 월드컵과 후보 8행을 저장한 뒤 월드컵 ID를 돌려준다. {@link IdempotencyService#execute}의 action이라
	 * 기존 행을 잠그지 않는다(상품은 잠금 없는 SELECT로 읽는다, 잠금 순서 규칙). 상품이 이 검사와 저장 사이에 내려가도 허용한다: 진열 상태는
	 * 읽은 시점 기준이고 내려간 상품이 든 월드컵은 ROC-299가 다룬다.
	 */
	private UUID createWorldCup(UUID companyId, JsonNode body) {
		WorldCupCreateRequest.Validated request = WorldCupCreateRequest.validate(body);
		requireUsableCandidates(companyId, request.productIds());
		// saveAndFlush로 월드컵 행을 먼저 넣어 후보 외래 키가 만족되게 하고, 후보는 중복이 없음을 확인한 뒤 저장한다.
		WorldCup saved = this.worldCups
			.saveAndFlush(WorldCup.byCompany(request.title(), request.description(), companyId));
		this.candidates.saveAllAndFlush(request.productIds()
			.stream()
			.map((productId) -> new WorldCupCandidate(saved.getId(), productId))
			.toList());
		return saved.getId();
	}

	/**
	 * 후보 규칙을 검사한다. 하나라도 어기면 아무것도 저장하지 않는다. 순서: 중복 → 쓸 수 없는 상품 → 자사 테스트 상품 없음. 다른 기업의
	 * 테스트 상품은 없는·내린 상품과 같은 {@code PRODUCT_NOT_AVAILABLE}로 알려 그 상품이 있는지·누구 것인지 드러내지 않는다.
	 */
	private void requireUsableCandidates(UUID companyId, List<UUID> productIds) {
		Set<UUID> seen = new HashSet<>();
		Set<UUID> duplicated = new LinkedHashSet<>();
		for (UUID productId : productIds) {
			if (!seen.add(productId)) {
				duplicated.add(productId);
			}
		}
		if (!duplicated.isEmpty()) {
			throw invalidCandidate(REASON_DUPLICATE, duplicated);
		}

		Map<UUID, ProductRow> rows = this.products.findProducts(productIds);
		List<UUID> unavailable = productIds.stream()
			.filter((productId) -> !isUsable(rows.get(productId), companyId))
			.toList();
		if (!unavailable.isEmpty()) {
			throw invalidCandidate(REASON_NOT_AVAILABLE, unavailable);
		}

		boolean hasOwnTestProduct = rows.values()
			.stream()
			.anyMatch((row) -> "upcoming".equals(row.productType()) && companyId.equals(row.companyId()));
		if (!hasOwnTestProduct) {
			throw new BusinessException(ErrorCode.INVALID_WORLD_CUP_CANDIDATE,
					ErrorCode.INVALID_WORLD_CUP_CANDIDATE.message(), Map.of(REASON_DETAIL, REASON_NO_OWN_PRODUCT));
		}
	}

	/** 진열 중인 기존 상품이거나 자사의 진열 중 테스트 상품이다. */
	private static boolean isUsable(ProductRow row, UUID companyId) {
		if (row == null || !row.isListed()) {
			return false;
		}
		return "existing".equals(row.productType()) || companyId.equals(row.companyId());
	}

	private static BusinessException invalidCandidate(String reason, Collection<UUID> productIds) {
		List<String> ids = productIds.stream().map(UUID::toString).toList();
		return new BusinessException(ErrorCode.INVALID_WORLD_CUP_CANDIDATE,
				ErrorCode.INVALID_WORLD_CUP_CANDIDATE.message(),
				Map.of(REASON_DETAIL, reason, PRODUCT_IDS_DETAIL, ids));
	}

	/**
	 * 내 월드컵 목록(진행 중·닫힘 모두). 쿼리 파라미터는 문자열 그대로 받아 여기서 검사한다. 빈 문자열은 생략과 같다.
	 * @param cursor 이전 응답의 nextCursor. 비어 있으면 처음부터
	 * @param size 1~100 정수. 비어 있으면 20
	 * @throws BusinessException 401 {@code UNAUTHORIZED}, 403 {@code FORBIDDEN}, 403 {@code ACCOUNT_SUSPENDED}, 400
	 * {@code INVALID_INPUT}(틀린 항목을 모두 details.fields에)
	 */
	@Transactional(readOnly = true)
	public WorldCupPage list(AuthenticatedAccount account, String cursor, String size) {
		UUID companyId = this.guard.requireActive(account);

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
			throw new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
					Map.of("fields", invalid));
		}

		// 한 행 더 읽어 다음 페이지가 있는지 본다. 커서의 시각 자리에는 createdAt을 넣는다.
		List<CompanyWorldCupItem> rows = this.query.findPage(companyId, after, pageSize + 1);
		if (rows.size() <= pageSize) {
			return new WorldCupPage(rows, null);
		}
		List<CompanyWorldCupItem> page = rows.subList(0, pageSize);
		CompanyWorldCupItem last = page.get(page.size() - 1);
		return new WorldCupPage(page, new ShoppingProductCursor(last.createdAt(), last.id()).encode());
	}

	/**
	 * 월드컵을 내린다(닫는다). 이미 닫혀 있으면 아무것도 바꾸지 않고 현재 상태를 돌려준다.
	 *
	 * <p>
	 * 정지 기업도 내릴 수 있다. 상품 내리기({@code CompanyProductService.hide})와 같이 기업 상태를 보지 않고 소유만 확인한다. 노출을
	 * 줄이는 멱등 동작이라 막으면 정지 기업의 월드컵이 계속 열려 있기 때문이다.
	 * @param worldCupId 경로의 월드컵 ID 문자열. 형식 오류를 기업 확인 뒤에 알리려고 문자열로 받는다
	 * @throws BusinessException 401 {@code UNAUTHORIZED}(토큰 없음), 403 {@code FORBIDDEN}(기업 아님), 400
	 * {@code INVALID_INPUT}(fields {@code worldCupId}), 404 {@code WORLD_CUP_NOT_FOUND}, 403 {@code FORBIDDEN_COMPANY}
	 */
	@Transactional
	public CompanyWorldCupItem close(AuthenticatedAccount account, String worldCupId) {
		Ownership.requireCompany(account);
		UUID id = parseWorldCupId(worldCupId);
		Owner owner = this.query.findOwner(id).orElseThrow(() -> new BusinessException(ErrorCode.WORLD_CUP_NOT_FOUND));
		// 월드컵 내용을 읽기 전에 소유를 확인한다. 운영자 월드컵(companyId null)과 다른 기업의 월드컵은 거부한다.
		Ownership.requireOwnedBy(account, owner.companyId());
		this.query.close(id);
		// 조건부 update가 0건이어도(이미 닫힘, 동시에 다른 요청이 먼저 닫음) 읽은 현재 상태가 그 요청이 정한 닫은 시각이다.
		return this.query.find(id).orElseThrow(() -> new BusinessException(ErrorCode.WORLD_CUP_NOT_FOUND));
	}

	/**
	 * uuid 8-4-4-4-12 형식만 받는다(대소문자 무관). {@link UUID#fromString}은 "1-1-1-1-1" 같은 줄인 형식도 받아 주므로 자리를 직접
	 * 확인한다.
	 */
	private static UUID parseWorldCupId(String value) {
		if (value == null || !WorldCupCreateRequest.isUuid(value)) {
			throw new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
					Map.of("fields", List.of(field("worldCupId", "월드컵 ID 형식이 올바르지 않습니다."))));
		}
		return UUID.fromString(value);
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

	public record WorldCupPage(List<CompanyWorldCupItem> items, String nextCursor) {
	}

}
