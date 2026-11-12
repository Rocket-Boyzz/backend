package com.naeilmarket.rocket.dashboard;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.jdbc.core.JdbcTemplate;

import com.naeilmarket.rocket.consumer.entity.AgeGroup;
import com.naeilmarket.rocket.consumer.entity.Gender;

/**
 * 대시보드 지표 테스트(API 테스트·TC-DASH 연결 코드)가 함께 쓰는 데이터 준비 도우미.
 *
 * <p>
 * 지표의 원천은 {@code behaviorEvent}뿐이라 이벤트 행을 직접 넣는다. 발생 시각({@code occurredAt})을 테스트가 정해야 KST 날짜 경계와 운영
 * 기간을 확인할 수 있는데, 행동 이벤트 API는 브라우저가 보낸 시각을, 가상 주문 API는 서버 시각을 쓰기 때문이다. 구매 이벤트는 가상 주문
 * API가 남기는 것과 같은 모양(주문·주문 항목 1개·{@code virtual_purchase} 1건, 수량 1)으로 넣어 {@code virtualOrderId} 제약을 지킨다.
 * 테스트끼리 같은 DB를 쓰므로 기업·상품·소비자는 매번 새로 만들고, 확인은 그 상품 ID로 좁힌다.
 *
 * <p>
 * 이벤트 행의 {@code ageGroup}·{@code gender}는 서버가 기록할 때처럼 넣는 순간의 소비자 프로필({@code consumer} 행)에서 채운다. 소비자를
 * 프로필 없이 만들면 {@link #DEFAULT_AGE_GROUP}·{@link #DEFAULT_GENDER}(20대·여)다. 프로필이 바뀐 소비자는
 * {@link #changeProfile}로 바꾼 뒤 이벤트를 넣는다(이미 넣은 행은 그대로라 기록 시점 값이 남는다).
 */
public class MetricsTestData {

	public static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

	private static final int PRICE = 3000;

	/** 프로필을 정하지 않은 소비자의 연령대·성별. */
	public static final AgeGroup DEFAULT_AGE_GROUP = AgeGroup.TWENTIES;

	public static final Gender DEFAULT_GENDER = Gender.FEMALE;

	private final JdbcTemplate jdbc;

	public MetricsTestData(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 그 KST 날짜의 그 KST 시각. */
	public static Instant kst(LocalDate date, LocalTime time) {
		return date.atTime(time).atZone(SEOUL).toInstant();
	}

	public UUID insertCompany() {
		String loginId = "co_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		String bizRegNo = String.valueOf(ThreadLocalRandom.current().nextLong(1_000_000_000L, 10_000_000_000L));
		return this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash") values (?, ?, ?, 'unused')
				returning id
				""", UUID.class, "지표기업-" + UUID.randomUUID().toString().substring(0, 8), bizRegNo, loginId);
	}

	/** 승인돼 진열된 그 기업의 테스트 상품(upcoming): 등록 건(approved)·수정본·진열 상품을 서로 잇는다. */
	public TestProduct insertListedProduct(UUID companyId, Instant listedAt) {
		return insertListedProduct(companyId, listedAt, insertCategory(), PRICE, null, null);
	}

	/**
	 * 그 카테고리·가격·전체 중량의 테스트 상품(가격 위치, ROC-138). 승인 때처럼 수정본과 진열 상품에 같은 중량을 넣는다.
	 * @param totalAmount 전체 중량. {@code null}이면 V8 전 승인처럼 중량·단위가 없다
	 */
	public TestProduct insertListedProduct(UUID companyId, Instant listedAt, int categoryId, int price,
			BigDecimal totalAmount, String amountUnit) {
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("companyId", "imageType", "storageKey", "mimeType", "byteSize")
				values (?, 'upload', ?, 'image/png', 1024) returning id
				""", UUID.class, companyId, "product-images/" + UUID.randomUUID() + ".png");
		UUID draftId = this.jdbc.queryForObject("""
				insert into "productDraft" ("companyId", "entryPath") values (?, 'direct') returning id
				""", UUID.class, companyId);
		String name = "지표 상품 " + UUID.randomUUID().toString().substring(0, 8);
		UUID revisionId = this.jdbc.queryForObject("""
				insert into "productRevision"
				  ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel", "keyFeatures",
				   keywords, description, "mainProductImageId", "totalAmount", "amountUnit")
				values (?, 1, ?, ?, ?, '120g', '간편 조리', array['지표'], '기업이 쓴 상품 설명', ?, ?, ?) returning id
				""", UUID.class, draftId, name, categoryId, price, imageId, totalAmount, amountUnit);
		UUID productId = this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", "companyId", name, price, "unitLabel", description,
				  keywords, "mainProductImageId", "publishedProductRevisionId", "listedAt", "createdAt", "updatedAt",
				  "totalAmount", "amountUnit")
				values ('upcoming', ?, ?, ?, ?, '120g', '기업이 쓴 상품 설명', array['지표'], ?, ?, ?, ?, ?, ?, ?)
				returning id
				""", UUID.class, categoryId, companyId, name, price, imageId, revisionId, utc(listedAt), utc(listedAt),
				utc(listedAt), totalAmount, amountUnit);
		this.jdbc.update("""
				update "productDraft" set status = 'approved', "latestProductRevisionId" = ?, "productId" = ?
				where id = ?
				""", revisionId, productId, draftId);
		return new TestProduct(productId, categoryId, name);
	}

	/** 기업과 연결되지 않은 기존 상품(existing, companyId NULL). */
	public TestProduct insertExistingProduct() {
		int categoryId = insertCategory();
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1) returning id
				""", UUID.class, "product-images/" + UUID.randomUUID() + ".png");
		String name = "기존 상품 " + UUID.randomUUID().toString().substring(0, 8);
		UUID productId = this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", name, price, "unitLabel", description, "mainProductImageId")
				values ('existing', ?, ?, ?, '1개', '설명', ?) returning id
				""", UUID.class, categoryId, name, PRICE, imageId);
		return new TestProduct(productId, categoryId, name);
	}

	/** 상품을 그 시각에 내린다. 내리기 API(ROC-131·178)와 같이 status·updatedAt·hiddenAt을 함께 바꾼다. */
	public void hide(TestProduct product, Instant hiddenAt) {
		this.jdbc.update("""
				update product set status = 'hidden', "updatedAt" = ?, "hiddenAt" = ? where id = ?
				""", utc(hiddenAt), utc(hiddenAt), product.id());
	}

	public UUID insertConsumer() {
		return insertConsumer("active", DEFAULT_AGE_GROUP, DEFAULT_GENDER);
	}

	/** 그 연령대·성별인 활동 중 소비자. */
	public UUID insertConsumer(AgeGroup ageGroup, Gender gender) {
		return insertConsumer("active", ageGroup, gender);
	}

	public UUID insertWithdrawnConsumer() {
		return insertConsumer("withdrawn", DEFAULT_AGE_GROUP, DEFAULT_GENDER);
	}

	/** 소비자 프로필을 바꾼다. 이후에 넣는 이벤트 행부터 새 값이다. */
	public void changeProfile(UUID consumerId, AgeGroup ageGroup, Gender gender) {
		int updated = this.jdbc.update("update consumer set \"ageGroup\" = ?, gender = ? where id = ?", ageGroup.label(),
				gender.label(), consumerId);
		if (updated != 1) {
			throw new IllegalStateException("없는 소비자: " + consumerId);
		}
	}

	/** 상품 상세 조회(product_view) 1건. */
	public void view(TestProduct product, UUID consumerId, Instant occurredAt) {
		event(product, consumerId, "product_view", occurredAt);
	}

	/** {@code virtual_purchase}가 아닌 이벤트(impression·product_view·cart_add) 1건. */
	public void event(TestProduct product, UUID consumerId, String eventType, Instant occurredAt) {
		events(product, List.of(consumerId), eventType, occurredAt);
	}

	/**
	 * 소비자마다 {@code virtual_purchase}가 아닌 이벤트 1건씩, 모두 같은 시각. JDBC 배치 한 번으로 넣는다. 연령대·성별은 그 소비자의 지금
	 * 프로필이다.
	 */
	public void events(TestProduct product, List<UUID> consumerIds, String eventType, Instant occurredAt) {
		List<Object[]> rows = new ArrayList<>();
		for (UUID consumerId : consumerIds) {
			rows.add(new Object[] { UUID.randomUUID(), eventType, product.id(), product.categoryId(), PRICE,
					utc(occurredAt), consumerId });
		}
		requireOneRowEach(this.jdbc.batchUpdate("""
				insert into "behaviorEvent" (id, "eventType", "consumerId", "productId", "categoryId", "ageGroup", gender,
				  "presentedPrice", "occurredAt")
				select ?, ?, c.id, ?, ?, c."ageGroup", c.gender, ?, ? from consumer c where c.id = ?
				""", rows), consumerIds);
	}

	/** 가상 주문 1건(항목 1개, 수량 1)과 그 구매 이벤트 1건. 구매 이벤트 시각은 주문 시각과 같다(ADR-028). */
	public void purchase(TestProduct product, UUID consumerId, Instant occurredAt) {
		purchase(product, consumerId, occurredAt, 1);
	}

	/**
	 * 가상 주문 1건(항목 1개, 그 수량)과 그 구매 이벤트 1건. 수량이 몇 개든 구매 이벤트는 주문 항목마다 1건이다(ADR-028).
	 * @param quantity 1~99(주문 항목·이벤트의 제약)
	 */
	public void purchase(TestProduct product, UUID consumerId, Instant occurredAt, int quantity) {
		purchases(product, List.of(consumerId), occurredAt, quantity);
	}

	/** 소비자마다 {@link #purchase(TestProduct, UUID, Instant)} 한 번씩(수량 1), 모두 같은 시각. */
	public void purchases(TestProduct product, List<UUID> consumerIds, Instant occurredAt) {
		purchases(product, consumerIds, occurredAt, 1);
	}

	/** 그 상품의 {@code product_view}·{@code virtual_purchase} 행 수. 지표가 세는 이벤트가 없다는 전제를 확인할 때 쓴다. */
	public long countViewsAndPurchases(TestProduct product) {
		Long count = this.jdbc.queryForObject("""
				select count(*) from "behaviorEvent"
				where "productId" = ? and "eventType" in ('product_view', 'virtual_purchase')
				""", Long.class, product.id());
		return (count != null) ? count : 0;
	}

	/**
	 * 가상 주문 1건(항목 1개, 수량 1)과 그 구매 이벤트 1건을 넣고 주문 ID를 돌려준다. 가격 평가(ROC-317)를 그 주문에 달 때 쓴다.
	 * @param orderedAt 주문 시각 = 구매 이벤트 시각
	 */
	public UUID purchaseOrder(TestProduct product, UUID consumerId, Instant orderedAt) {
		return purchases(product, List.of(consumerId), orderedAt, 1).get(0);
	}

	/** 구매 이벤트 없이 주문과 주문 항목만 넣고 주문 ID를 돌려준다(항목 1개, 수량 1). */
	public UUID orderWithoutPurchaseEvent(TestProduct product, UUID consumerId, Instant orderedAt) {
		return insertOrders(product, List.of(consumerId), orderedAt, 1, false).get(0);
	}

	/** 이미 있는 주문에 항목 하나를 더한다(수량 1). 같은 주문 안의 다른 상품 평가가 섞이지 않는지 볼 때 쓴다. */
	public void addOrderItem(UUID orderId, TestProduct product, int position) {
		this.jdbc.update("""
				insert into "virtualOrderItem" ("virtualOrderId", "productId", quantity, "presentedPrice", "productName",
				  "position")
				values (?, ?, 1, ?, ?, ?)
				""", orderId, product.id(), PRICE, product.name(), position);
	}

	/**
	 * 주문 항목 한 건의 가격 평가(ROC-314 {@code priceRating})를 넣는다. 평가 제출 시각은 주문 시각과 따로 정한다.
	 * @param rating {@code expensive}·{@code fair}·{@code cheap}
	 * @param ratedAt 평가를 저장한 시각({@code priceRating."createdAt"})
	 */
	public void rate(UUID orderId, TestProduct product, String rating, Instant ratedAt) {
		this.jdbc.update("""
				insert into "priceRating" ("virtualOrderId", "productId", rating, "createdAt") values (?, ?, ?, ?)
				""", orderId, product.id(), rating, utc(ratedAt));
	}

	/**
	 * 새 소비자 {@code count}명이 각자 그 상품을 주문(구매 이벤트 포함)하고 같은 평가를 남긴다. 소표본 경계(29·30·31건)처럼 평가가 많이 필요한 테스트가
	 * 쓰며, 소비자·주문·평가를 JDBC 배치로 넣는다.
	 */
	public void rateNewOrders(TestProduct product, String rating, int count, Instant orderedAt, Instant ratedAt) {
		List<UUID> orderIds = purchases(product, insertConsumers(count), orderedAt, 1);
		List<Object[]> rows = new ArrayList<>();
		for (UUID orderId : orderIds) {
			rows.add(new Object[] { orderId, product.id(), rating, utc(ratedAt) });
		}
		this.jdbc.batchUpdate("""
				insert into "priceRating" ("virtualOrderId", "productId", rating, "createdAt") values (?, ?, ?, ?)
				""", rows);
	}

	/**
	 * 활동 중인 소비자 {@code count}명을 SQL 한 문장으로 넣는다. 수천 명 표본(TC-DASH-004 사사오입)을 한 명씩 넣으면 테스트가 느려서다. 돌려주는
	 * ID의 순서는 정하지 않는다.
	 */
	public List<UUID> insertConsumers(int count) {
		return insertConsumers(count, DEFAULT_AGE_GROUP, DEFAULT_GENDER);
	}

	/** 그 연령대·성별인 활동 중 소비자 {@code count}명. {@link #insertConsumers(int)}와 같이 SQL 한 문장으로 넣는다. */
	public List<UUID> insertConsumers(int count, AgeGroup ageGroup, Gender gender) {
		return this.jdbc.queryForList("""
				insert into consumer (nickname, "ageGroup", gender, status)
				select '지표소비자-' || gen_random_uuid(), ?, ?, 'active' from generate_series(1, ?)
				returning id
				""", UUID.class, ageGroup.label(), gender.label(), count);
	}

	/**
	 * 소비자마다 가상 주문 1건(항목 1개, 그 수량)과 그 구매 이벤트 1건. 표마다 JDBC 배치 한 번으로 넣으려고 주문 ID를 여기서 정한다(행마다
	 * {@code returning id}를 받지 않는다).
	 * @return 소비자 순서대로 만든 주문 ID
	 */
	private List<UUID> purchases(TestProduct product, List<UUID> consumerIds, Instant occurredAt, int quantity) {
		return insertOrders(product, consumerIds, occurredAt, quantity, true);
	}

	/**
	 * @param withPurchaseEvent {@code false}이면 주문·주문 항목만 넣고 구매 이벤트는 넣지 않는다(가격 평가 SQL이 이벤트와 관계없이 주문 시각으로
	 * 세는지 보려고 쓴다. 실제 가상 주문 API는 늘 구매 이벤트를 함께 남긴다)
	 */
	private List<UUID> insertOrders(TestProduct product, List<UUID> consumerIds, Instant occurredAt, int quantity,
			boolean withPurchaseEvent) {
		List<UUID> orderIds = new ArrayList<>();
		List<Object[]> orders = new ArrayList<>();
		List<Object[]> items = new ArrayList<>();
		List<Object[]> events = new ArrayList<>();
		for (UUID consumerId : consumerIds) {
			UUID orderId = UUID.randomUUID();
			orderIds.add(orderId);
			orders.add(new Object[] { orderId, "T-" + UUID.randomUUID(), consumerId, (long) PRICE * quantity,
					utc(occurredAt) });
			items.add(new Object[] { orderId, product.id(), quantity, PRICE, product.name() });
			events.add(new Object[] { UUID.randomUUID(), product.id(), product.categoryId(), PRICE, quantity, orderId,
					utc(occurredAt), consumerId });
		}
		this.jdbc.batchUpdate("""
				insert into "virtualOrder" (id, "orderNo", "consumerId", "purchasePath", "totalAmount", "createdAt")
				values (?, ?, ?, 'direct', ?, ?)
				""", orders);
		this.jdbc.batchUpdate("""
				insert into "virtualOrderItem" ("virtualOrderId", "productId", quantity, "presentedPrice", "productName",
				  "position")
				values (?, ?, ?, ?, ?, 0)
				""", items);
		if (withPurchaseEvent) {
			requireOneRowEach(this.jdbc.batchUpdate("""
					insert into "behaviorEvent" (id, "eventType", "consumerId", "productId", "categoryId", "ageGroup", gender,
					  "presentedPrice", quantity, "virtualOrderId", "occurredAt")
					select ?, 'virtual_purchase', c.id, ?, ?, c."ageGroup", c.gender, ?, ?, ?, ? from consumer c where c.id = ?
					""", events), consumerIds);
		}
		return orderIds;
	}

	private UUID insertConsumer(String status, AgeGroup ageGroup, Gender gender) {
		return this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender, status) values (?, ?, ?, ?) returning id
				""", UUID.class, "지표소비자-" + UUID.randomUUID(), ageGroup.label(), gender.label(), status);
	}

	/** 이벤트 행은 소비자 행에서 프로필을 읽어 넣으므로, 없는 소비자면 0행이 된다. 조용히 넘어가지 않고 실패한다. */
	private static void requireOneRowEach(int[] counts, List<UUID> consumerIds) {
		for (int i = 0; i < counts.length; i++) {
			if (counts[i] != 1) {
				throw new IllegalStateException("없는 소비자라 이벤트를 넣지 못했다: " + consumerIds.get(i));
			}
		}
	}

	/** 세부 카테고리(depth 3)와 그 위 대·중분류. 단위는 세부 카테고리에만 준다(가격 위치, ROC-138). */
	public int insertLeafCategory(String amountUnit) {
		int top = insertCategory(null, 1, "g");
		int middle = insertCategory(top, 2, "g");
		return insertCategory(middle, 3, amountUnit);
	}

	/** 그 카테고리의 진열 중인 기존 상품(existing). 가격 통계 표본이 된다(ROC-123 표본 조건). */
	public UUID insertExistingProduct(int categoryId, int price, BigDecimal totalAmount, String amountUnit) {
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1) returning id
				""", UUID.class, "product-images/" + UUID.randomUUID() + ".png");
		return this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", name, price, "unitLabel", description,
				  "mainProductImageId", "totalAmount", "amountUnit")
				values ('existing', ?, '기존 상품', ?, '1개', '설명', ?, ?, ?) returning id
				""", UUID.class, categoryId, price, imageId, totalAmount, amountUnit);
	}

	/**
	 * 그 카테고리의 진열 중인 기존 상품(existing)을 이벤트를 넣을 수 있는 {@link TestProduct}로 돌려준다(카테고리 비교, ROC-199). 중량이 없어
	 * 가격 통계 표본에는 들어가지 않는다.
	 */
	public TestProduct insertExistingTestProduct(int categoryId) {
		UUID id = insertExistingProduct(categoryId, PRICE, null, null);
		String name = this.jdbc.queryForObject("select name from product where id = ?", String.class, id);
		return new TestProduct(id, categoryId, name);
	}

	/** 카테고리 이름. 카테고리 비교 응답의 {@code categoryName}과 맞춰 볼 때 쓴다. */
	public String categoryName(int categoryId) {
		return this.jdbc.queryForObject("select name from category where id = ?", String.class, categoryId);
	}

	private int insertCategory(Integer parentCategoryId, int depth, String amountUnit) {
		return this.jdbc.queryForObject("""
				insert into category ("parentCategoryId", depth, name, "amountUnit", "naverCategoryCode") values (?, ?, ?, ?, 'T-' || gen_random_uuid()) returning id
				""", Integer.class, parentCategoryId, depth, "지표카테고리-" + UUID.randomUUID(), amountUnit);
	}

	private int insertCategory() {
		return this.jdbc.queryForObject("insert into category (depth, name, \"naverCategoryCode\") values (1, ?, 'T-' || gen_random_uuid()) returning id", Integer.class,
				"지표카테고리-" + UUID.randomUUID());
	}

	private static OffsetDateTime utc(Instant instant) {
		return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
	}

	/** 준비한 상품. 이벤트 행의 {@code categoryId}·주문 항목의 상품명을 채울 때 쓴다. */
	public record TestProduct(UUID id, int categoryId, String name) {
	}

}
