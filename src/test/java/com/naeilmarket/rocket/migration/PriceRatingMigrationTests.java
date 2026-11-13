package com.naeilmarket.rocket.migration;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.dashboard.MetricsTestData;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V17(가격 평가 표 "priceRating", ROC-314, 저장소 ADR 2026-11-12-price-rating)이 만든 표의 제약을 확인한다. 공용 스키마(public)에
 * 최신까지 적용된 상태에서 시작하고, 소비자·상품·주문은 매번 새로 만들어 다른 테스트와 섞이지 않는다. 문장마다 자동 커밋이라 행이
 * 남는다.
 *
 * <p>
 * TC 시나리오 없음: ROC-314 — 표 추가. 이 클래스는 .feature가 아직 없는 동안의 단위 테스트다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PriceRatingMigrationTests {

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	@DisplayName("ROC-314: V17 마이그레이션(가격 평가 표)이 V16 다음에 성공으로 적용된다")
	void appliesV17AfterV16() {
		List<String> appliedVersions = this.jdbc.queryForList(
				"select version from flyway_schema_history where success and version is not null order by installed_rank",
				String.class);

		assertThat(appliedVersions).containsSubsequence("16", "17");
	}

	@Test
	@DisplayName("ROC-314: 주문 품목의 평가를 저장하면 createdAt은 DB가 채운다")
	void insertsRatingForOrderItem() {
		OrderItem item = orderItem();

		insertRating(item.orderId(), item.productId(), "fair");

		assertThat(this.jdbc.queryForObject("""
				select "createdAt" is not null from "priceRating" where "virtualOrderId" = ? and "productId" = ?
				""", Boolean.class, item.orderId(), item.productId())).isTrue();
	}

	@Test
	@DisplayName("ROC-314: rating은 expensive·fair·cheap만 받는다(NULL·다른 값은 거절)")
	void ratingMustBeAllowedValue() {
		OrderItem item = orderItem();

		assertThatThrownBy(() -> insertRating(item.orderId(), item.productId(), "good"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("priceRating_rating_check");
		assertThatThrownBy(() -> insertRating(item.orderId(), item.productId(), null))
			.isInstanceOf(DataIntegrityViolationException.class);
		assertThat(this.jdbc.queryForObject("select count(*) from \"priceRating\" where \"virtualOrderId\" = ?",
				Integer.class, item.orderId())).isZero();
	}

	@Test
	@DisplayName("ROC-314: 같은 주문·상품의 평가는 기본 키가 하나만 받는다")
	void ratingIsUniquePerOrderItem() {
		OrderItem item = orderItem();
		insertRating(item.orderId(), item.productId(), "cheap");

		assertThatThrownBy(() -> insertRating(item.orderId(), item.productId(), "expensive"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("priceRating_pkey");
	}

	@Test
	@DisplayName("ROC-314: 그 주문의 품목이 아닌 상품·없는 주문은 복합 외래 키가 거절한다")
	void ratingMustReferenceOrderItem() {
		OrderItem item = orderItem();
		TestProduct notOrdered = new MetricsTestData(this.jdbc).insertExistingProduct();

		assertThatThrownBy(() -> insertRating(item.orderId(), notOrdered.id(), "fair"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("priceRating_virtualOrderId_productId_fkey");
		assertThatThrownBy(() -> insertRating(UUID.randomUUID(), item.productId(), "fair"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("priceRating_virtualOrderId_productId_fkey");
	}

	@Test
	@DisplayName("ROC-314: 주문을 지우면(주문 품목 cascade) 그 평가도 함께 지워진다")
	void deletingOrderDeletesRating() {
		OrderItem item = orderItem();
		insertRating(item.orderId(), item.productId(), "fair");

		// 구매 이벤트(behaviorEvent)가 주문을 참조하므로 테스트에서만 먼저 지운다. 운영에는 주문을 지우는 API가 없다.
		this.jdbc.update("delete from \"behaviorEvent\" where \"virtualOrderId\" = ?", item.orderId());
		this.jdbc.update("delete from \"virtualOrder\" where id = ?", item.orderId());

		assertThat(this.jdbc.queryForObject("select count(*) from \"priceRating\" where \"virtualOrderId\" = ?",
				Integer.class, item.orderId())).isZero();
	}

	@Test
	@DisplayName("ROC-314: 표와 모든 컬럼에 설명(comment)이 있다")
	void tableAndColumnsHaveComments() {
		assertThat(this.jdbc.queryForObject("select obj_description('\"priceRating\"'::regclass)", String.class))
			.isNotBlank();
		assertThat(this.jdbc.queryForList("""
				select a.attname from pg_attribute a
				where a.attrelid = '"priceRating"'::regclass and a.attnum > 0 and not a.attisdropped
				  and col_description(a.attrelid, a.attnum) is null
				""", String.class)).isEmpty();
	}

	private record OrderItem(UUID orderId, UUID productId) {
	}

	/** 소비자가 상품 하나를 산 주문 한 건(주문 항목 1개). */
	private OrderItem orderItem() {
		MetricsTestData data = new MetricsTestData(this.jdbc);
		UUID consumerId = data.insertConsumer();
		TestProduct product = data.insertExistingProduct();
		data.purchase(product, consumerId, Instant.now());
		UUID orderId = this.jdbc.queryForObject("select id from \"virtualOrder\" where \"consumerId\" = ?", UUID.class,
				consumerId);
		return new OrderItem(orderId, product.id());
	}

	private void insertRating(UUID orderId, UUID productId, String rating) {
		this.jdbc.update("""
				insert into "priceRating" ("virtualOrderId", "productId", rating) values (?, ?, ?)
				""", orderId, productId, rating);
	}

}
