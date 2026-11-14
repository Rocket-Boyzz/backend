package com.naeilmarket.rocket.virtualorder.persistence;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;

import com.naeilmarket.rocket.productimage.storage.ImageStorage;
import com.naeilmarket.rocket.virtualorder.dto.VirtualOrderResponse;

/**
 * 가상 주문을 SQL로 읽고 쓴다. 상품은 엔티티 없이 주문과 구매 이벤트에 필요한 컬럼(id·name·price·categoryId)만 읽는다.
 * 주문 조회(상세·목록, ROC-128)의 상품명·가격·수량은 주문 당시 스냅샷(virtualOrderItem)이다. 품목의 대표 이미지 주소와 진열
 * 상태만 지금 상품 값을 조인해 읽는다(ROC-309, docs/adr/2026-11-12-virtual-order-item-product.md). 상품 종류와 내 가격 평가도
 * 같은 쿼리에서 읽는다(ROC-314, docs/adr/2026-11-12-price-rating.md).
 */
@Repository
public class VirtualOrderStore {

	private static final String LISTED_PRODUCTS_SQL = """
			select id, name, price, "categoryId"
			from product
			where id = any(?) and status = 'listed'""";

	private static final String ORDER_COLUMNS_SQL = """
			select id, "orderNo", "purchasePath", "totalAmount", "payLabel", "createdAt"
			from "virtualOrder"
			""";

	// 지금 대표 이미지·진열 상태(ROC-309)와 상품 종류·내 가격 평가(ROC-314)는 품목 쿼리에 조인해 함께 읽는다. 품목마다 상품·이미지·평가를
	// 따로 읽지 않는다(N+1 없음).
	// mainProductImageId는 not null 외래 키라 이미지 행은 늘 있지만, 없어도 품목이 빠지지 않도록 이미지는 left join이다.
	// 평가는 주문·상품 한 쌍에 많아야 한 행(기본 키)이라 left join이 품목 행을 늘리지 않고, 평가하지 않은 품목은 null이다.
	private static final String ORDER_ITEMS_SQL = """
			select oi."virtualOrderId", oi."productId", oi."productName", oi."presentedPrice", oi.quantity,
			  p.status as "productStatus", p."productType", i."storageKey", r.rating as "priceRating"
			from "virtualOrderItem" oi
			join product p on p.id = oi."productId"
			left join "productImage" i on i.id = p."mainProductImageId"
			left join "priceRating" r on r."virtualOrderId" = oi."virtualOrderId" and r."productId" = oi."productId"
			""";

	private static final RowMapper<OrderRow> ORDER_ROW = (rs, rowNum) -> new OrderRow(rs.getObject("id", UUID.class),
			rs.getString("orderNo"), rs.getString("purchasePath"), rs.getLong("totalAmount"), rs.getString("payLabel"),
			rs.getObject("createdAt", OffsetDateTime.class).toInstant());

	private final NamedParameterJdbcTemplate jdbc;

	private final ImageStorage imageStorage;

	VirtualOrderStore(NamedParameterJdbcTemplate jdbc, ImageStorage imageStorage) {
		this.jdbc = jdbc;
		this.imageStorage = imageStorage;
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
	 * 주문 항목을 넣는다. 상품명·가격은 주문 당시 값을 그대로 복사하고, {@code position}은 목록 순서(요청 items 순서)로
	 * 0부터 넣는다(ROC-128).
	 */
	public void insertItems(UUID orderId, List<NewItem> items) {
		String sql = """
				insert into "virtualOrderItem" ("virtualOrderId", "productId", quantity, "presentedPrice", "productName",
				  "position")
				values (:orderId, :productId, :quantity, :presentedPrice, :productName, :position)""";
		SqlParameterSource[] batch = new SqlParameterSource[items.size()];
		for (int position = 0; position < items.size(); position++) {
			NewItem item = items.get(position);
			batch[position] = new MapSqlParameterSource().addValue("orderId", orderId)
				.addValue("productId", item.productId())
				.addValue("quantity", item.quantity())
				.addValue("presentedPrice", item.presentedPrice())
				.addValue("productName", item.productName())
				.addValue("position", position);
		}
		this.jdbc.batchUpdate(sql, batch);
	}

	/**
	 * 주문의 주문자(소비자 ID). 주문이 없으면 빈 값. 상세 조회가 주문 내용을 읽기 전에 소유를 확인할 때 쓴다(ADR-009, NFR-006).
	 */
	public Optional<UUID> findConsumerId(UUID orderId) {
		return this.jdbc
			.queryForList("select \"consumerId\" from \"virtualOrder\" where id = :orderId",
					new MapSqlParameterSource("orderId", orderId), UUID.class)
			.stream()
			.findFirst();
	}

	/**
	 * 저장한 주문과 항목 스냅샷을 읽는다. 같은 Idempotency-Key 재요청의 응답(처음 201 본문, ROC-126)과 주문 상세(ROC-128)에 쓴다.
	 * 상품을 내리거나 이름·가격을 바꿔도 주문 당시 값이 나온다. 항목은 {@code position} 순서(요청 items 순서)다.
	 *
	 * <p>
	 * 주문자를 조건에 넣지 않는다. 부르는 쪽이 {@link #findConsumerId}로 소유를 먼저 확인하거나, 토큰 계정의 멱등 기록에서 얻은 주문
	 * ID만 넘긴다.
	 */
	public Optional<VirtualOrderResponse> findOrder(UUID orderId) {
		List<OrderRow> rows = this.jdbc.query(ORDER_COLUMNS_SQL + " where id = :orderId",
				new MapSqlParameterSource("orderId", orderId), ORDER_ROW);
		if (rows.isEmpty()) {
			return Optional.empty();
		}
		List<VirtualOrderResponse.Item> items = this.jdbc.query(ORDER_ITEMS_SQL
				+ " where oi.\"virtualOrderId\" = :orderId order by oi.\"position\"",
				new MapSqlParameterSource("orderId", orderId), (rs, rowNum) -> item(rs));
		return Optional.of(rows.get(0).withItems(items));
	}

	/**
	 * 소비자 본인 주문 전체의 합계와 주문 수를 집계 쿼리 한 번으로 읽는다(ROC-338). 항목을 읽지 않아 N+1이 없다. 주문이 없으면
	 * {@code coalesce}로 {@code (0, 0)}이다. 인덱스 {@code virtualOrder_consumerId_createdAt_idx}의 첫 컬럼({@code consumerId})으로
	 * 그 소비자의 주문만 찾고 {@code totalAmount}는 행에서 읽는다(커버링 인덱스는 아니다).
	 * @param consumerId 토큰의 소비자 ID. 요청 값은 쓰지 않는다
	 */
	public OrderSummary summarize(UUID consumerId) {
		return this.jdbc.queryForObject(
				"select coalesce(sum(\"totalAmount\"), 0) as total, count(*) as orders from \"virtualOrder\" "
						+ "where \"consumerId\" = :consumerId",
				new MapSqlParameterSource("consumerId", consumerId),
				(rs, rowNum) -> new OrderSummary(rs.getLong("total"), rs.getLong("orders")));
	}

	/** 소비자의 주문 합계와 주문 수. */
	public record OrderSummary(long totalAmount, long orderCount) {
	}

	/**
	 * 소비자의 주문 행(항목 없음)을 createdAt 내림차순, 같으면 id 내림차순으로 읽는다(keyset). 항목은 부르는 쪽이 페이지를 자른 뒤
	 * 남은 주문만 {@link #findItems}로 한 번에 읽는다(N+1 없음, 다음 페이지 확인용으로 더 읽은 행의 항목은 읽지 않음).
	 *
	 * <p>
	 * 인덱스 {@code virtualOrder_consumerId_createdAt_idx (consumerId, createdAt)}를 쓴다. 행 비교
	 * {@code (createdAt, id) < (…)}는 이 인덱스의 조건이 되지 못해 {@code createdAt <= …}를 함께 둔다. 같은 시각 안의 id 순서는
	 * 인덱스 밖에서 정렬한다(한 소비자의 같은 시각 주문은 드물다).
	 * @param after 이 위치 다음부터. {@code null}이면 처음부터
	 * @param limit 최대 주문 수
	 */
	public List<OrderRow> findOrderRows(UUID consumerId, VirtualOrderCursor after, int limit) {
		StringBuilder sql = new StringBuilder(ORDER_COLUMNS_SQL).append(" where \"consumerId\" = :consumerId");
		MapSqlParameterSource params = new MapSqlParameterSource("consumerId", consumerId);
		if (after != null) {
			sql.append(" and \"createdAt\" <= :afterCreatedAt and (\"createdAt\", id) < (:afterCreatedAt, :afterId)");
			params.addValue("afterCreatedAt", OffsetDateTime.ofInstant(after.createdAt(), ZoneOffset.UTC))
				.addValue("afterId", after.id());
		}
		sql.append(" order by \"createdAt\" desc, id desc limit :limit");
		params.addValue("limit", limit);
		return this.jdbc.query(sql.toString(), params, ORDER_ROW);
	}

	/**
	 * 여러 주문의 항목을 한 번에 주문별·position 순서로 읽는다. id 목록은 배열 바인드 변수 하나로 넘긴다
	 * ({@link #findListedProducts}와 같은 방식).
	 * @return 주문 ID → 항목(position 순서). 항목이 없는 주문은 키가 없다
	 */
	public Map<UUID, List<VirtualOrderResponse.Item>> findItems(List<UUID> orderIds) {
		Map<UUID, List<VirtualOrderResponse.Item>> items = new HashMap<>();
		if (orderIds.isEmpty()) {
			return items;
		}
		Object[] ids = orderIds.toArray();
		RowCallbackHandler collect = (rs) -> items
			.computeIfAbsent(rs.getObject("virtualOrderId", UUID.class), (orderId) -> new ArrayList<>())
			.add(item(rs));
		this.jdbc.getJdbcOperations().query((connection) -> {
			PreparedStatement ps = connection.prepareStatement(ORDER_ITEMS_SQL
					+ " where oi.\"virtualOrderId\" = any(?) order by oi.\"virtualOrderId\", oi.\"position\"");
			ps.setArray(1, connection.createArrayOf("uuid", ids));
			return ps;
		}, collect);
		return items;
	}

	private VirtualOrderResponse.Item item(ResultSet rs) throws SQLException {
		String storageKey = rs.getString("storageKey");
		String imageUrl = (storageKey != null) ? this.imageStorage.publicUrl(storageKey) : null;
		return new VirtualOrderResponse.Item(rs.getObject("productId", UUID.class), rs.getString("productName"),
				rs.getInt("presentedPrice"), rs.getInt("quantity"), imageUrl, rs.getString("productStatus"),
				rs.getString("productType"), rs.getString("priceRating"));
	}

	/**
	 * 저장할 주문 품목. 상품명·가격은 주문 당시 진열 중인 상품 값을 복사한다.
	 */
	public record NewItem(UUID productId, String productName, int presentedPrice, int quantity) {
	}

	/**
	 * @param categoryId 주문 시점 상품의 세부 카테고리. 구매 이벤트(virtual_purchase)의 categoryId가 된다
	 */
	public record ListedProduct(UUID id, String name, int price, int categoryId) {
	}

	/**
	 * 항목을 붙이기 전의 주문 한 행.
	 */
	public record OrderRow(UUID id, String orderNo, String purchasePath, long totalAmount, String payLabel,
			Instant createdAt) {

		public VirtualOrderResponse withItems(List<VirtualOrderResponse.Item> items) {
			return new VirtualOrderResponse(this.id, this.orderNo, this.purchasePath, this.totalAmount, this.payLabel,
					items, this.createdAt);
		}

	}

}
