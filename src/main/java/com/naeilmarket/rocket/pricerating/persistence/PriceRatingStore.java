package com.naeilmarket.rocket.pricerating.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 가격 평가 {@code "priceRating"}(V17, ROC-314)을 SQL로 읽고 쓴다. 평가는 추가만 하고 고치지 않는다. 주문·상품·소유자는 부르는
 * 쪽이 먼저 확인한다.
 */
@Repository
public class PriceRatingStore {

	private final JdbcTemplate jdbc;

	PriceRatingStore(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * 주문 품목인 상품의 종류({@code product."productType"}, {@code existing}·{@code upcoming}). 그 주문에 없는 상품이면 빈
	 * 값이다. 내려간(hidden) 상품도 주문 품목이면 읽는다.
	 */
	public Optional<String> findProductType(UUID orderId, UUID productId) {
		return this.jdbc.queryForList("""
				select p."productType"
				from "virtualOrderItem" oi
				join product p on p.id = oi."productId"
				where oi."virtualOrderId" = ? and oi."productId" = ?""", String.class, orderId, productId)
			.stream()
			.findFirst();
	}

	/**
	 * 평가를 저장한다. 같은 주문·상품의 행이 이미 있으면 아무것도 하지 않는다. 동시에 들어온 요청이 둘이어도 기본 키가 막아 한 행만
	 * 남고, 나중 요청은 먼저 요청의 커밋을 기다린 뒤 건너뛴다.
	 * @return 새로 넣었으면 저장한 시각({@code createdAt}, DB가 정한 값), 이미 있어 건너뛰었으면 빈 값
	 */
	public Optional<Instant> insertIfAbsent(UUID orderId, UUID productId, String rating) {
		return this.jdbc.queryForList("""
				insert into "priceRating" ("virtualOrderId", "productId", rating)
				values (?, ?, ?)
				on conflict ("virtualOrderId", "productId") do nothing
				returning "createdAt"
				""", OffsetDateTime.class, orderId, productId, rating)
			.stream()
			.findFirst()
			.map(OffsetDateTime::toInstant);
	}

	/**
	 * 이미 저장된 평가. 두 번째 제출 응답(409)이 처음 값을 알려 줄 때 쓴다.
	 */
	public Optional<String> findRating(UUID orderId, UUID productId) {
		return this.jdbc.queryForList("""
				select rating from "priceRating" where "virtualOrderId" = ? and "productId" = ?""", String.class,
				orderId, productId)
			.stream()
			.findFirst();
	}

}
