package com.naeilmarket.rocket.insight.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

import org.springframework.stereotype.Service;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.dashboard.service.KstDateRange;
import com.naeilmarket.rocket.dashboard.service.RequestedPeriod;
import com.naeilmarket.rocket.insight.dto.InsightHistoryResponse;
import com.naeilmarket.rocket.insight.persistence.AiInsightRepository;
import com.naeilmarket.rocket.insight.persistence.AiInsightSummary;
import com.naeilmarket.rocket.product.entity.Product;
import com.naeilmarket.rocket.product.persistence.ProductRepository;

/**
 * 저장된 인사이트 생성 기록의 목록·상세(ROC-230, docs/adr/2026-11-09-insight-history.md). 읽기만 하고 AI 서버를 부르지 않는다. 화면이 탭에
 * 들어올 때 생성 요청(POST) 대신 이것을 부른다.
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>확인 순서는 접수({@link InsightService})와 같다: 기업 아님 403 {@code FORBIDDEN} → 상품 없음 404 {@code PRODUCT_NOT_FOUND} → 다른
 * 기업 상품·기존 상품 403 {@code FORBIDDEN_COMPANY} → (목록) 기간 형식·순서 400 {@code INVALID_RANGE}. 고유 조회자 0명이어도
 * {@code NO_DATA}로 거절하지 않는다(기록을 읽을 뿐이다).</li>
 * <li>기간은 접수와 같은 규칙({@link RequestedPeriod})으로 정규화하고, 정규화한 from·to와 <b>같은</b> 행만 준다(접수의 재사용 키와 같다).</li>
 * <li>오늘 만들 수 있는지는 접수의 재사용 기준(오늘 KST 접수일의 행이 있는지)과 같다.</li>
 * <li>상세는 토큰의 기업과 경로의 상품이 모두 맞는 행만 준다. 아니면 404 {@code NOT_FOUND}(다른 상품·다른 기업의 기록이 있는지 알리지 않는다).</li>
 * </ul>
 */
@Service
public class InsightHistoryService {

	private final ProductRepository products;

	private final AiInsightRepository results;

	private final Clock clock;

	public InsightHistoryService(ProductRepository products, AiInsightRepository results, Clock clock) {
		this.products = products;
		this.results = results;
		this.clock = clock;
	}

	/**
	 * 그 상품·기간의 생성 기록(최신순)과 오늘 만들 수 있는지.
	 * @param from 기간 시작일 YYYY-MM-DD(KST). 생략하면 운영 기간 시작일
	 * @param to 기간 종료일 YYYY-MM-DD(KST). 생략하면 운영 기간 종료일
	 * @throws BusinessException 403 {@code FORBIDDEN}, 404 {@code PRODUCT_NOT_FOUND}, 403 {@code FORBIDDEN_COMPANY}, 400
	 * {@code INVALID_RANGE}
	 */
	public InsightHistoryResponse list(AuthenticatedAccount account, UUID productId, String from, String to) {
		Instant now = this.clock.instant();
		Product product = ownedProduct(account, productId);
		KstDateRange operating = KstDateRange.operatingPeriod(product.getListedAt(), product.getHiddenAt(), now);
		KstDateRange period = RequestedPeriod.resolve(from, to, operating);

		List<AiInsightSummary> rows = this.results.findHistory(product.getCompanyId(), product.getId(), period.from(),
				period.to());
		LocalDate today = KstDateRange.kstDate(now);
		boolean canCreateToday = rows.stream().noneMatch((row) -> row.requestedDate().equals(today));
		List<InsightHistoryResponse.Item> items = rows.stream()
			.map((row) -> new InsightHistoryResponse.Item(row.id(), row.completedAt(), row.traceId()))
			.toList();
		return new InsightHistoryResponse(period.from().toString(), period.to().toString(), items, canCreateToday,
				canCreateToday ? null : KstDateRange.nextKstMidnight(now));
	}

	/**
	 * 저장된 리포트 하나의 결과(작업 조회 응답의 {@code result}와 같은 모양, AI가 준 JSON 그대로).
	 * @throws BusinessException 403 {@code FORBIDDEN}, 404 {@code PRODUCT_NOT_FOUND}, 403 {@code FORBIDDEN_COMPANY}, 404
	 * {@code NOT_FOUND}(이 상품의 기록이 아님)
	 */
	public JsonNode detail(AuthenticatedAccount account, UUID productId, UUID insightId) {
		Product product = ownedProduct(account, productId);
		return this.results.findResult(product.getCompanyId(), product.getId(), insightId)
			.orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
	}

	private Product ownedProduct(AuthenticatedAccount account, UUID productId) {
		Ownership.requireCompany(account);
		Product product = this.products.findById(productId)
			.orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_NOT_FOUND));
		// 기존 상품은 companyId가 NULL이라 여기서 FORBIDDEN_COMPANY로 거부된다.
		Ownership.requireOwnedBy(account, product.getCompanyId());
		return product;
	}

}
