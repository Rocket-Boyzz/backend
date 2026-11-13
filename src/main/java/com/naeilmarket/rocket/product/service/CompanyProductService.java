package com.naeilmarket.rocket.product.service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.product.entity.Product;
import com.naeilmarket.rocket.product.persistence.ProductRepository;
import com.naeilmarket.rocket.productdraft.entity.ProductDraft;
import com.naeilmarket.rocket.productdraft.persistence.ProductDraftRepository;
import com.naeilmarket.rocket.worldcup.service.WorldCupAutoClose;

/**
 * 기업의 자사 상품 내리기(API 명세서 §7, FR-048, ADR-006, ADR 2026-11-02-product-hide). 기업은 진열 중인 자사 상품을 승인 없이 내릴
 * 수 있다.
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>확인 순서: 기업 아님 403 {@code FORBIDDEN}(경로 규칙이 먼저 거른다) → 상품 없음 404 {@code PRODUCT_NOT_FOUND} → 기업과 연결되지
 * 않은 기존 상품·다른 기업 상품 403 {@code FORBIDDEN_COMPANY} → 본문 {@code status}가 {@code hidden}이 아님 400
 * {@code INVALID_STATUS}. 소유 확인이 입력 검증보다 먼저라, 남의 상품에는 본문과 관계없이 403이다.</li>
 * <li>상품 행을 행 잠금(PESSIMISTIC_WRITE, PostgreSQL에서는 {@code FOR NO KEY UPDATE})으로 읽은 뒤 바꾼다. 이미 내린 상품이면 바꾸지 않고 같은 응답을 준다(멱등).</li>
 * <li>행을 지우지 않는다. 내리기 전에 쌓인 행동 이벤트·가상 주문·지표는 그대로 남는다. 내린 뒤의 공개 조회·행동 이벤트·가상 주문은
 * 각 API가 {@code status = 'listed'}로 거른다(ShoppingProductQuery·BehaviorEventService·VirtualOrderStore).</li>
 * <li>다시 진열(hidden → listed)하지 않는다. 등록 건은 approved로 남아 수정본 저장·진열 요청도 계속 409 {@code PRODUCT_LISTED}다.</li>
 * <li>그 상품이 후보인 진행 중 월드컵은 같은 트랜잭션에서 닫는다({@link WorldCupAutoClose}, ROC-299). 모인 우승 결과는 남는다. 이미 내린
 * 상품을 다시 내려도 부르므로 열려 있는 채 남은 월드컵이 있으면 이때 닫힌다. 응답은 바뀌지 않는다. 상품을 내리는 새 경로를 만들면 그
 * 경로도 같은 트랜잭션에서 이 서비스를 불러야 한다.</li>
 * </ul>
 */
@Service
public class CompanyProductService {

	private static final String STATUS_FIELD = "status";

	private final ProductRepository products;

	private final ProductDraftRepository drafts;

	private final JdbcTemplate jdbc;

	private final WorldCupAutoClose worldCupAutoClose;

	public CompanyProductService(ProductRepository products, ProductDraftRepository drafts, JdbcTemplate jdbc,
			WorldCupAutoClose worldCupAutoClose) {
		this.products = products;
		this.drafts = drafts;
		this.jdbc = jdbc;
		this.worldCupAutoClose = worldCupAutoClose;
	}

	/**
	 * 자사 상품을 내린다.
	 * @param body 요청 본문 JSON 그대로. 본문이 없으면 {@code null}. 소유 확인 뒤에 검사한다
	 * @throws BusinessException 401 {@code UNAUTHORIZED}, 403 {@code FORBIDDEN}, 404 {@code PRODUCT_NOT_FOUND}, 403
	 * {@code FORBIDDEN_COMPANY}, 400 {@code INVALID_STATUS}
	 */
	@Transactional
	public HiddenProduct hide(AuthenticatedAccount account, UUID productId, JsonNode body) {
		Ownership.requireCompany(account);
		Product product = this.products.findByIdForUpdate(productId)
			.orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_NOT_FOUND));
		// 기존 상품은 companyId가 NULL이라 여기서 FORBIDDEN_COMPANY로 거부된다.
		Ownership.requireOwnedBy(account, product.getCompanyId());
		requireHiddenStatus(body);
		if (!Product.STATUS_HIDDEN.equals(product.getStatus())) {
			product.hide(databaseNow());
		}
		// 상품 행을 잠근 뒤 월드컵 행을 잠근다(잠금 순서). 이미 내린 상품이어도 부른다.
		this.worldCupAutoClose.closeOpenContaining(product.getId());
		UUID productDraftId = this.drafts.findByProductId(product.getId()).map(ProductDraft::getId).orElse(null);
		return new HiddenProduct(product, productDraftId);
	}

	/**
	 * 바꿀 수 있는 값은 {@code hidden} 하나다. 본문이 없거나 객체가 아니거나, {@code status}가 없거나 문자열이 아니거나 정확히 {@code hidden}이
	 * 아니면(대소문자·공백을 고치지 않음) 거부한다.
	 */
	private static void requireHiddenStatus(JsonNode body) {
		JsonNode status = (body != null && body.isObject()) ? body.get(STATUS_FIELD) : null;
		if (status == null || !status.isString() || !Product.STATUS_HIDDEN.equals(status.stringValue())) {
			throw new BusinessException(ErrorCode.INVALID_STATUS);
		}
	}

	/**
	 * DB 시계(clock_timestamp). 내린 시각(updatedAt·hiddenAt, ROC-178)을 상품 행의 다른 시각(승인 때의 listedAt·updatedAt)과 같은
	 * 시계로 매긴다.
	 */
	private Instant databaseNow() {
		Timestamp now = this.jdbc.queryForObject("select clock_timestamp()", Timestamp.class);
		return Objects.requireNonNull(now).toInstant();
	}

	/**
	 * 내린 상품과 그 상품을 만든 등록 건 ID. 등록 건과 이어지지 않은 상품이면 {@code productDraftId}는 {@code null}이다.
	 */
	public record HiddenProduct(Product product, UUID productDraftId) {
	}

}
