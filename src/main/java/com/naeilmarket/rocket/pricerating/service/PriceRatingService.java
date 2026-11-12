package com.naeilmarket.rocket.pricerating.service;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.consumer.entity.Consumer;
import com.naeilmarket.rocket.consumer.persistence.ConsumerRepository;
import com.naeilmarket.rocket.pricerating.dto.PriceRatingResponse;
import com.naeilmarket.rocket.pricerating.persistence.PriceRatingStore;
import com.naeilmarket.rocket.pricerating.service.PriceRatingRequest.Validated;
import com.naeilmarket.rocket.virtualorder.persistence.VirtualOrderStore;

/**
 * 가상 주문 품목의 가격 평가 저장(ROC-314, docs/adr/2026-11-12-price-rating.md, FR-028·SCR-012). 주문한 테스트 상품(upcoming)의
 * 가격이 비싼지·적당한지·싼지를 소비자가 한 번 제출한다.
 *
 * <p>
 * 판정 순서(앞에서 걸리면 거기서 끝난다, 주문 조회 {@code VirtualOrderService#detail}과 맞춘다):
 * <ol>
 * <li>역할: 소비자가 아니면 403 {@code CONSUMER_ONLY}(경로 규칙 {@code /virtual-orders/**}), 토큰 없음 401.</li>
 * <li>소비자 상태: 행이 없으면 401 {@code UNAUTHORIZED}, 탈퇴했으면 403 {@code ACCOUNT_WITHDRAWN}.</li>
 * <li>형식: 경로 주문 ID, 본문 {@code productId}·{@code rating}의 틀린 항목을 모두 모아 400 {@code INVALID_INPUT}
 * ({@link PriceRatingRequest}).</li>
 * <li>주문: 없으면 404 {@code ORDER_NOT_FOUND}, 다른 소비자의 주문이면 403 {@code FORBIDDEN_ORDER}(주문 내용을 읽기 전에 소유를
 * 확인한다, ADR-009).</li>
 * <li>품목: 주문에 없는 상품이면 404 {@code ORDER_ITEM_NOT_FOUND}, 기존 상품(existing)이면 400
 * {@code PRICE_RATING_NOT_ALLOWED}. 진열에서 내려간(hidden) 상품도 주문 품목이면 받는다.</li>
 * <li>저장: 같은 주문·상품의 평가가 이미 있으면 값이 같든 다르든 409 {@code PRICE_RATING_ALREADY_SUBMITTED}이고
 * {@code details.rating}에 이미 저장된 값을 담는다(화면이 네트워크 재시도를 성공처럼 다룰 수 있게). 동시에 들어와도 기본 키가 막아
 * 한 번만 저장된다.</li>
 * </ol>
 *
 * <p>
 * 소비자는 항상 토큰의 계정이다. 행동 이벤트({@code behaviorEvent})는 기록하지 않는다. {@code Idempotency-Key}는 받지 않는다
 * (공통 ADR-012는 가상 주문·진열 요청만): 두 번째 제출이 항상 409라 재시도가 안전하다.
 */
@Service
public class PriceRatingService {

	/** {@code PRICE_RATING_ALREADY_SUBMITTED}의 {@code details} 키. 이미 저장된 평가 값이다. */
	static final String RATING_DETAIL = "rating";

	private static final String EXISTING_PRODUCT_TYPE = "existing";

	private final ConsumerRepository consumers;

	private final VirtualOrderStore orders;

	private final PriceRatingStore ratings;

	PriceRatingService(ConsumerRepository consumers, VirtualOrderStore orders, PriceRatingStore ratings) {
		this.consumers = consumers;
		this.orders = orders;
		this.ratings = ratings;
	}

	/**
	 * @param virtualOrderId 경로의 주문 ID 문자열. 형식 오류를 소비자 상태 확인 뒤에 알리려고 문자열로 받는다
	 * @param body 요청 본문 {@code { productId, rating }}(JSON 값 그대로). 없으면 {@code null}
	 * @throws BusinessException 위 판정 순서의 오류
	 */
	@Transactional
	public PriceRatingResponse submit(AuthenticatedAccount account, String virtualOrderId, JsonNode body) {
		UUID consumerId = Ownership.requireConsumer(account);
		requireActiveConsumer(consumerId);
		Validated request = PriceRatingRequest.validate(virtualOrderId, body);

		UUID orderConsumerId = this.orders.findConsumerId(request.virtualOrderId())
			.orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND));
		Ownership.requireOrderOwner(account, orderConsumerId);

		String productType = this.ratings.findProductType(request.virtualOrderId(), request.productId())
			.orElseThrow(() -> new BusinessException(ErrorCode.ORDER_ITEM_NOT_FOUND));
		if (EXISTING_PRODUCT_TYPE.equals(productType)) {
			throw new BusinessException(ErrorCode.PRICE_RATING_NOT_ALLOWED);
		}

		Optional<Instant> createdAt = this.ratings.insertIfAbsent(request.virtualOrderId(), request.productId(),
				request.rating());
		if (createdAt.isEmpty()) {
			throw alreadySubmitted(request);
		}
		return new PriceRatingResponse(request.virtualOrderId(), request.productId(), request.rating(),
				createdAt.get());
	}

	/**
	 * 이미 저장된 평가를 담은 409. 위 INSERT가 건너뛴 뒤(동시 요청이면 먼저 요청의 커밋을 기다린 뒤) 읽으므로 행이 보인다. 평가는
	 * 지우지 않으므로 행이 없을 수는 없고, 없으면 서버 오류(500)로 남긴다.
	 */
	private BusinessException alreadySubmitted(Validated request) {
		String stored = this.ratings.findRating(request.virtualOrderId(), request.productId())
			.orElseThrow(() -> new IllegalStateException("price rating vanished after insert was skipped"));
		return new BusinessException(ErrorCode.PRICE_RATING_ALREADY_SUBMITTED,
				ErrorCode.PRICE_RATING_ALREADY_SUBMITTED.message(), Map.of(RATING_DETAIL, stored));
	}

	/**
	 * accessToken은 만료까지 유효하므로(ADR-008) 탈퇴 뒤에도 남은 토큰으로 들어올 수 있다. 행이 없으면 토큰의 계정을 알 수 없어 401로
	 * 본다(주문·월드컵 결과 저장과 같다).
	 */
	private void requireActiveConsumer(UUID consumerId) {
		Consumer consumer = this.consumers.findById(consumerId)
			.orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
		if (consumer.isWithdrawn()) {
			throw new BusinessException(ErrorCode.ACCOUNT_WITHDRAWN);
		}
	}

}
