package com.naeilmarket.rocket.virtualorder.persistence;

import java.sql.PreparedStatement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;

import com.naeilmarket.rocket.virtualorder.dto.VirtualOrderResponse;

/**
 * 가상 주문을 SQL로 읽고 쓴다. 상품은 엔티티 없이 주문과 구매 이벤트에 필요한 컬럼(id·name·price·categoryId)만 읽는다.
 */
@Repository
public class VirtualOrderStore {

	private static final String LISTED_PRODUCTS_SQL = """
			select id, name, price, "categoryId"
			from product
			where id = any(?) and status = 'listed'""";

	private final NamedParameterJdbcTemplate jdbc;

	VirtualOrderStore(NamedParameterJdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * 진열 중(status = 'listed')인 상품만 읽는다. 없거나 내린 상품은 결과에서 빠진다.
	 *
	 * <p>
	 * id 목록은 배열 바인드 변수 하나({@code = any(?)})로 넘긴다. {@code in (:ids)}는 id마다 바인드 변수를 펼쳐서
	 * PostgreSQL 바인드 변수 한도(65,535개)를 넘으면 실패한다. 행동 이벤트의 상품 확인(BehaviorEventService)과 같은 방식이다.
	 */
	public List<ListedProduct> findListedProducts(Collection<UUID> productIds) {
		Object[] ids = productIds.toArray();
		return this.jdbc.getJdbcOperations().query((connection) -> {
			PreparedStatement ps = connection.prepareStatement(LISTED_PRODUCTS_SQL);
			ps.setArray(1, connection.createArrayOf("uuid", ids));
			return ps;
		}, (rs, rowNum) -> new ListedProduct(rs.getObject("id", UUID.class), rs.getString("name"), rs.getInt("price"),
				rs.getInt("categoryId")));
	}

	/**
	 * 주문 한 행을 넣고 만든 주문 ID를 돌려준다.
	 */
	public UUID insertOrder(String orderNo, UUID consumerId, String purchasePath, long totalAmount, String payLabel,
			Instant createdAt) {
		String sql = """
				insert into "virtualOrder" ("orderNo", "consumerId", "purchasePath", "totalAmount", "payLabel",
				  "createdAt")
				values (:orderNo, :consumerId, :purchasePath, :totalAmount, :payLabel, :createdAt)
				returning id""";
		MapSqlParameterSource params = new MapSqlParameterSource().addValue("orderNo", orderNo)
			.addValue("consumerId", consumerId)
			.addValue("purchasePath", purchasePath)
			.addValue("totalAmount", totalAmount)
			.addValue("payLabel", payLabel)
			.addValue("createdAt", OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC));
		return this.jdbc.queryForObject(sql, params, UUID.class);
	}

	/**
	 * 주문 항목을 넣는다. 상품명·가격은 주문 당시 값을 그대로 복사한다.
	 */
	public void insertItems(UUID orderId, List<VirtualOrderResponse.Item> items) {
		String sql = """
				insert into "virtualOrderItem" ("virtualOrderId", "productId", quantity, "presentedPrice", "productName")
				values (:orderId, :productId, :quantity, :presentedPrice, :productName)""";
		SqlParameterSource[] batch = items.stream()
			.map((item) -> new MapSqlParameterSource().addValue("orderId", orderId)
				.addValue("productId", item.productId())
				.addValue("quantity", item.quantity())
				.addValue("presentedPrice", item.presentedPrice())
				.addValue("productName", item.productName()))
			.toArray(SqlParameterSource[]::new);
		this.jdbc.batchUpdate(sql, batch);
	}

	/**
	 * 저장한 주문과 항목 스냅샷을 읽는다. 같은 Idempotency-Key 재요청의 응답(처음 201 본문)을 만들 때 쓴다(ROC-126). 상품을
	 * 내리거나 이름·가격을 바꿔도 주문 당시 값이 나온다. 항목 순서는 정하지 않는다({@code virtualOrderItem}에 순서 컬럼이 없다).
	 * @param consumerId 주문자. 다른 소비자의 주문이면 빈 값이다
	 */
	public Optional<VirtualOrderResponse> findOrder(UUID orderId, UUID consumerId) {
		List<VirtualOrderResponse.Item> items = this.jdbc.query("""
				select "productId", "productName", "presentedPrice", quantity
				from "virtualOrderItem" where "virtualOrderId" = :orderId""",
				new MapSqlParameterSource("orderId", orderId),
				(rs, rowNum) -> new VirtualOrderResponse.Item(rs.getObject("productId", UUID.class),
						rs.getString("productName"), rs.getInt("presentedPrice"), rs.getInt("quantity")));
		return this.jdbc.query("""
				select id, "orderNo", "purchasePath", "totalAmount", "payLabel", "createdAt"
				from "virtualOrder" where id = :orderId and "consumerId" = :consumerId""",
				new MapSqlParameterSource().addValue("orderId", orderId).addValue("consumerId", consumerId),
				(rs, rowNum) -> new VirtualOrderResponse(rs.getObject("id", UUID.class), rs.getString("orderNo"),
						rs.getString("purchasePath"), rs.getLong("totalAmount"), rs.getString("payLabel"), items,
						rs.getObject("createdAt", OffsetDateTime.class).toInstant()))
			.stream()
			.findFirst();
	}

	/**
	 * @param categoryId 주문 시점 상품의 세부 카테고리. 구매 이벤트(virtual_purchase)의 categoryId가 된다
	 */
	public record ListedProduct(UUID id, String name, int price, int categoryId) {
	}

}
