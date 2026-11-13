package com.naeilmarket.rocket.dashboard.persistence;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.dashboard.MetricsTestData;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.CategoryBaselineCounts;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.CoreCounts;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.PriceRatingCounts;
import com.naeilmarket.rocket.dashboard.service.MetricsUnit;

import static com.naeilmarket.rocket.dashboard.MetricsTestData.kst;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-134 핵심 지표·ROC-135 추이·ROC-136 고객군·ROC-138 수집 점검 집계 SQL이 V1 인덱스 {@code behaviorEvent ("productId", "eventType", "occurredAt")}를 쓸 수 있는 모양인지
 * 본다(대시보드 3초, NFR-010). 테스트 DB는 행이 적어 플래너가 순차 탐색을 고를 수 있으므로, 이 트랜잭션에서만 순차 탐색을 끄고 계획을 본다.
 * 조건 컬럼에 함수·형 변환을 씌우면 인덱스를 쓸 수 없어 이 테스트가 실패한다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ProductMetricsQueryTests {

	private static final LocalDate DAY = LocalDate.of(2026, 10, 23);

	private static final String INDEX = "behaviorEvent_productId_eventType_occurredAt_idx";

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@Test
	@DisplayName("ROC-134·138: 핵심 지표 SQL은 노출(impression)을 더해 세도 상품·이벤트 종류·발생 시각 인덱스로 찾고 표 전체를 읽지 않는다")
	void coreSqlUsesProductEventTypeOccurredAtIndex() {
		List<String> plan = new TransactionTemplate(this.transactionManager).execute((status) -> {
			this.jdbc.execute("set local enable_seqscan = off");
			return this.jdbc.queryForList("explain " + ProductMetricsQuery.coreSql(), String.class, UUID.randomUUID(),
					OffsetDateTime.parse("2026-10-25T15:00:00Z"), OffsetDateTime.parse("2026-11-08T15:00:00Z"));
		});

		String text = String.join("\n", plan);
		assertThat(text).as(text).contains(INDEX).doesNotContain("Seq Scan");
	}

	@Test
	@DisplayName("ROC-138: 직전 칸 노출 집계는 핵심 지표 SQL을 칸의 하루 범위로 다시 불러도 같은 인덱스로 찾고 표 전체를 읽지 않는다")
	void coreSqlWithOneCellRangeUsesIndex() {
		List<String> plan = new TransactionTemplate(this.transactionManager).execute((status) -> {
			this.jdbc.execute("set local enable_seqscan = off");
			return this.jdbc.queryForList("explain " + ProductMetricsQuery.coreSql(), String.class, UUID.randomUUID(),
					OffsetDateTime.parse("2026-11-06T15:00:00Z"), OffsetDateTime.parse("2026-11-07T15:00:00Z"));
		});

		String text = String.join("\n", plan);
		assertThat(text).as(text).contains(INDEX).doesNotContain("Seq Scan");
	}

	@Test
	@DisplayName("ROC-138: 핵심 지표 SQL은 consumerId별로 묶어 행 수·고유 수·고유 노출자·노출과 조회가 모두 있는 소비자 수를 센다")
	void coreSqlCountsImpressedViewers() {
		MetricsTestData data = new MetricsTestData(this.jdbc);
		TestProduct product = data.insertListedProduct(data.insertCompany(), kst(DAY.minusDays(1), LocalTime.NOON));
		UUID viewedTwiceAndBought = data.insertConsumer();
		UUID impressedOnly = data.insertConsumer();
		UUID viewedOnly = data.insertConsumer();
		UUID impressionOutsidePeriod = data.insertConsumer();
		UUID boughtOnly = data.insertConsumer();
		data.view(product, viewedTwiceAndBought, kst(DAY, LocalTime.of(12, 0)));
		data.view(product, viewedTwiceAndBought, kst(DAY, LocalTime.of(13, 0)));
		data.event(product, viewedTwiceAndBought, "impression", kst(DAY, LocalTime.of(14, 0)));
		data.purchase(product, viewedTwiceAndBought, kst(DAY, LocalTime.of(15, 0)));
		data.event(product, impressedOnly, "impression", kst(DAY, LocalTime.of(11, 0)));
		data.view(product, viewedOnly, kst(DAY, LocalTime.of(12, 0)));
		data.view(product, impressionOutsidePeriod, kst(DAY, LocalTime.of(12, 0)));
		data.event(product, impressionOutsidePeriod, "impression", kst(DAY.plusDays(1), LocalTime.NOON));
		data.purchase(product, boughtOnly, kst(DAY, LocalTime.of(16, 0)));
		data.event(product, boughtOnly, "cart_add", kst(DAY, LocalTime.of(10, 0)));

		CoreCounts counts = new ProductMetricsQuery(this.jdbc).countCore(product.id(),
				kst(DAY, LocalTime.MIDNIGHT), kst(DAY.plusDays(1), LocalTime.MIDNIGHT));

		// 조회 행 4(2+1+1)·구매 행 2, 조회자 3·구매자 2, 고유 노출자 2(기간 밖 노출 제외), 노출과 조회 모두 1(노출만·조회만·기간 밖 노출 제외)
		assertThat(counts).isEqualTo(new CoreCounts(4, 2, 3, 2, 2, 1));
	}

	private static final String PRODUCT_CATEGORY_INDEX = "product_categoryId_status_idx";

	private static final String EVENT_CATEGORY_INDEX = "behaviorEvent_categoryId_eventType_occurredAt_idx";

	@Test
	@DisplayName("ROC-199: 카테고리 비교 SQL은 상품(카테고리·상태)과 이벤트(카테고리·종류·발생 시각)를 V1 인덱스로 찾고 표 전체를 읽지 않는다")
	void categoryBaselineSqlUsesIndexes() {
		List<String> plan = new TransactionTemplate(this.transactionManager).execute((status) -> {
			this.jdbc.execute("set local enable_seqscan = off");
			return new NamedParameterJdbcTemplate(this.jdbc).queryForList(
					"explain " + ProductMetricsQuery.categoryBaselineSql(),
					ProductMetricsQuery.categoryBaselineParameters(1, UUID.randomUUID(),
							Instant.parse("2026-10-25T15:00:00Z"), Instant.parse("2026-11-08T15:00:00Z")),
					String.class);
		});

		String text = String.join("\n", plan);
		assertThat(text).as(text).doesNotContain("Seq Scan");
		assertThat(text).as(text).contains(PRODUCT_CATEGORY_INDEX).contains(EVENT_CATEGORY_INDEX);
		assertThat(Pattern.compile(Pattern.quote(EVENT_CATEGORY_INDEX)).matcher(text).results().count()).as(text)
			.isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-199: 카테고리 비교 SQL은 같은 세부 카테고리의 진열 중인 기존 상품과 다른 기업 테스트 상품을 상품마다 센 고유 수의 합으로 센다. 자사·내린 상품·다른 카테고리·기간 밖 이벤트는 세지 않는다")
	void categoryBaselineCountsSumsPerProduct() {
		MetricsTestData data = new MetricsTestData(this.jdbc);
		int category = data.insertLeafCategory("g");
		UUID companyK = data.insertCompany();
		UUID companyB = data.insertCompany();
		UUID companyC = data.insertCompany();
		UUID companyD = data.insertCompany();
		Instant listedAt = kst(DAY.minusDays(1), LocalTime.NOON);
		// 기존 상품 둘: 조회 3·구매 1, 조회 2·구매 2 → 조회 5·구매 3. 같은 소비자가 둘 다 조회해도 상품마다 센다
		List<UUID> shared = data.insertConsumers(3);
		TestProduct existing1 = data.insertExistingTestProduct(category);
		viewAndBuy(data, existing1, shared, 1);
		TestProduct existing2 = data.insertExistingTestProduct(category);
		viewAndBuy(data, existing2, shared.subList(0, 2), 2);
		// 다른 기업 테스트 상품: B 조회 4·구매 2, C 조회 3·구매 1, D는 구매만 2명(조회자가 없는 기업은 기업 수에 세지 않는다)
		viewAndBuy(data, data.insertListedProduct(companyB, listedAt, category, 3000, null, null),
				data.insertConsumers(4), 2);
		viewAndBuy(data, data.insertListedProduct(companyC, listedAt, category, 3000, null, null),
				data.insertConsumers(3), 1);
		TestProduct purchaseOnly = data.insertListedProduct(companyD, listedAt, category, 3000, null, null);
		data.purchases(purchaseOnly, data.insertConsumers(2), kst(DAY, LocalTime.of(15, 0)));
		// 세지 않는 것: 요청 기업(K)의 테스트 상품, 내린 기존·테스트 상품, 다른 세부 카테고리의 기존 상품, 기간 밖 이벤트
		viewAndBuy(data, data.insertListedProduct(companyK, listedAt, category, 3000, null, null),
				data.insertConsumers(5), 5);
		TestProduct hiddenExisting = data.insertExistingTestProduct(category);
		viewAndBuy(data, hiddenExisting, data.insertConsumers(5), 5);
		data.hide(hiddenExisting, kst(DAY.plusDays(1), LocalTime.NOON));
		TestProduct hiddenTest = data.insertListedProduct(data.insertCompany(), listedAt, category, 3000, null, null);
		viewAndBuy(data, hiddenTest, data.insertConsumers(5), 5);
		data.hide(hiddenTest, kst(DAY.plusDays(1), LocalTime.NOON));
		viewAndBuy(data, data.insertExistingTestProduct(data.insertLeafCategory("g")), data.insertConsumers(5), 5);
		List<UUID> outside = data.insertConsumers(5);
		data.events(existing1, outside, "product_view", kst(DAY.plusDays(1), LocalTime.NOON));
		// 기간 경계: 기간 시작일 00:00 KST 정각 이벤트는 포함(조회 2명, 그중 1명 구매), 끝 다음 날 00:00 KST 정각 이벤트는 제외(조회 2명·구매 2명)
		List<UUID> atStart = data.insertConsumers(2);
		data.events(existing1, atStart, "product_view", kst(DAY, LocalTime.MIDNIGHT));
		data.purchases(existing1, atStart.subList(0, 1), kst(DAY, LocalTime.MIDNIGHT));
		List<UUID> atEnd = data.insertConsumers(2);
		data.events(existing1, atEnd, "product_view", kst(DAY.plusDays(1), LocalTime.MIDNIGHT));
		data.purchases(existing1, atEnd, kst(DAY.plusDays(1), LocalTime.MIDNIGHT));

		CategoryBaselineCounts counts = new ProductMetricsQuery(this.jdbc).countCategoryBaseline(category, companyK,
				kst(DAY, LocalTime.MIDNIGHT), kst(DAY.plusDays(1), LocalTime.MIDNIGHT));

		// 기존 조회 7(3+2+시작 정각 2)·구매 4(1+2+시작 정각 1), 테스트 조회 7(4+3)·구매 5(2+1+2), 조회자가 있는 다른 기업 2곳(B·C).
		// 끝 다음 날 00:00 정각 이벤트와 다음 날 낮 이벤트는 세지 않는다
		assertThat(counts).isEqualTo(new CategoryBaselineCounts(7, 4, 7, 5, 2));
	}

	@Test
	@DisplayName("ROC-199: 카테고리 비교 SQL은 비교 상품에 이벤트가 없으면 0이다(NONE과 같다)")
	void categoryBaselineCountsNoneWithoutEvents() {
		MetricsTestData data = new MetricsTestData(this.jdbc);
		int category = data.insertLeafCategory("g");
		data.insertExistingTestProduct(category);

		CategoryBaselineCounts counts = new ProductMetricsQuery(this.jdbc).countCategoryBaseline(category,
				data.insertCompany(), kst(DAY, LocalTime.MIDNIGHT), kst(DAY.plusDays(1), LocalTime.MIDNIGHT));

		assertThat(counts).isEqualTo(CategoryBaselineCounts.NONE);
	}

	/** 소비자들이 그 날 12:00에 조회하고, 앞의 buyers명이 15:00에 구매한다. */
	private static void viewAndBuy(MetricsTestData data, TestProduct product, List<UUID> consumers, int buyers) {
		data.events(product, consumers, "product_view", kst(DAY, LocalTime.NOON));
		data.purchases(product, consumers.subList(0, buyers), kst(DAY, LocalTime.of(15, 0)));
	}

	@Test
	@DisplayName("ROC-135: 추이 SQL은 조회·구매를 읽는 두 곳 모두 상품·이벤트 종류·발생 시각 인덱스로 찾고 표 전체를 읽지 않는다")
	void trendSqlUsesProductEventTypeOccurredAtIndex() {
		List<String> plan = new TransactionTemplate(this.transactionManager).execute((status) -> {
			this.jdbc.execute("set local enable_seqscan = off");
			return new NamedParameterJdbcTemplate(this.jdbc).queryForList("explain " + ProductMetricsQuery.trendSql(),
					ProductMetricsQuery.trendParameters(UUID.randomUUID(), Instant.parse("2026-10-25T15:00:00Z"),
							Instant.parse("2026-11-08T15:00:00Z"), MetricsUnit.WEEK, Duration.ofDays(7)),
					String.class);
		});

		String text = String.join("\n", plan);
		assertThat(text).as(text).doesNotContain("Seq Scan");
		assertThat(Pattern.compile(Pattern.quote(INDEX)).matcher(text).results().count()).as(text).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-138: 수집 점검 SQL은 구매·조회를 읽는 두 곳 모두 상품·이벤트 종류·발생 시각 인덱스로 찾고 표 전체를 읽지 않는다")
	void buyersWithoutViewSqlUsesProductEventTypeOccurredAtIndex() {
		List<String> plan = new TransactionTemplate(this.transactionManager).execute((status) -> {
			this.jdbc.execute("set local enable_seqscan = off");
			return new NamedParameterJdbcTemplate(this.jdbc).queryForList(
					"explain " + ProductMetricsQuery.buyersWithoutViewSql(),
					ProductMetricsQuery.buyersWithoutViewParameters(UUID.randomUUID(),
							Instant.parse("2026-10-25T15:00:00Z"), Instant.parse("2026-11-08T15:00:00Z")),
					String.class);
		});

		String text = String.join("\n", plan);
		assertThat(text).as(text).doesNotContain("Seq Scan");
		assertThat(Pattern.compile(Pattern.quote(INDEX)).matcher(text).results().count()).as(text).isEqualTo(2);
	}

	@Test
	@DisplayName("ROC-136: 고객군 SQL은 세 축(grouping sets)을 한 번에 세며 상품·이벤트 종류·발생 시각 인덱스로 찾고 표 전체를 읽지 않는다")
	void segmentsSqlUsesProductEventTypeOccurredAtIndex() {
		List<String> plan = new TransactionTemplate(this.transactionManager).execute((status) -> {
			this.jdbc.execute("set local enable_seqscan = off");
			return this.jdbc.queryForList("explain " + ProductMetricsQuery.segmentsSql(), String.class,
					UUID.randomUUID(), OffsetDateTime.parse("2026-10-25T15:00:00Z"),
					OffsetDateTime.parse("2026-11-08T15:00:00Z"));
		});

		String text = String.join("\n", plan);
		assertThat(text).as(text).doesNotContain("Seq Scan");
		assertThat(Pattern.compile(Pattern.quote(INDEX)).matcher(text).results().count()).as(text).isEqualTo(1);
	}

	private static final String ITEM_PRODUCT_INDEX = "virtualOrderItem_productId_idx";

	private static final String ITEM_PK = "virtualOrderItem_pkey";

	private static final String PRICE_RATING_PK = "priceRating_pkey";

	private static final String ORDER_PK = "virtualOrder_pkey";

	private static final String ORDER_CREATED_AT_INDEX = "virtualOrder_consumerId_createdAt_idx";

	@Test
	@DisplayName("ROC-317: 순차 탐색을 끄면(enable_seqscan = off) 가격 평가 분포 SQL은 품목·평가·주문 세 표를 모두 인덱스로 찾는 계획이 있다(기본 계획의 평가 표 읽기는 보지 않는다)")
	void priceRatingsSqlHasIndexPathWhenSeqScanIsOff() {
		List<String> plan = new TransactionTemplate(this.transactionManager).execute((status) -> {
			this.jdbc.execute("set local enable_seqscan = off");
			return this.jdbc.queryForList("explain " + ProductMetricsQuery.priceRatingsSql(), String.class,
					UUID.randomUUID(), OffsetDateTime.parse("2026-10-25T15:00:00Z"),
					OffsetDateTime.parse("2026-11-08T15:00:00Z"));
		});

		String text = String.join("\n", plan);
		assertThat(text).as(text).doesNotContain("Seq Scan");
		assertThat(text).as(text).contains(PRICE_RATING_PK);
		// 품목은 상품 인덱스나 기본 키 중 하나다. 행이 적은 테스트 DB에서는 앞선 테스트가 넣은 데이터에 따라 플래너가 주문 쪽에서 시작해 기본 키로 품목을 찾기도 한다
		assertThat(text).as(text).containsAnyOf(ITEM_PRODUCT_INDEX, ITEM_PK);
		// 이 테스트는 순차 탐색을 끈 강제 계획에서 "세 표 모두 인덱스로 찾을 수 있다"만 본다. 기본 설정의 계획은 다르다(평가 표를 한 번 읽을 수 있다, ADR 2026-11-12-price-survey §7).
		// 주문은 기본 키나 (consumerId, createdAt) 인덱스 중 플래너가 행 수 추정으로 고른 쪽이다. 행이 적은 테스트 DB에서는 후자가 나온다(기본 키만 요구하면 실패한다)
		assertThat(text).as(text).containsAnyOf(ORDER_PK, ORDER_CREATED_AT_INDEX);
	}

	@Test
	@DisplayName("ROC-317: 가격 평가 분포 SQL은 이 상품의 평가를 답별로 센다. 주문 시각이 기간 안(시작 이상·끝 미만)인 것만 세고 평가 제출 시각·이벤트·다른 상품 평가는 보지 않는다")
	void priceRatingsCountsByAnswerWithinOrderPeriod() {
		MetricsTestData data = new MetricsTestData(this.jdbc);
		TestProduct product = data.insertListedProduct(data.insertCompany(), kst(DAY.minusDays(1), LocalTime.NOON));
		TestProduct other = data.insertListedProduct(data.insertCompany(), kst(DAY.minusDays(1), LocalTime.NOON));
		Instant start = kst(DAY, LocalTime.MIDNIGHT);
		Instant end = kst(DAY.plusDays(1), LocalTime.MIDNIGHT);
		Instant rated = kst(DAY.plusDays(5), LocalTime.NOON);
		// 기간 안: 시작 정각·한낮·끝 1초 전. 평가는 기간 뒤에 제출했다
		data.rate(data.purchaseOrder(product, data.insertConsumer(), start), product, "expensive", rated);
		data.rate(data.orderWithoutPurchaseEvent(product, data.insertConsumer(), kst(DAY, LocalTime.NOON)), product,
				"fair", rated);
		data.rate(data.purchaseOrder(product, data.insertConsumer(), end.minusSeconds(1)), product, "fair", rated);
		// 기간 밖: 시작 1초 전·끝 정각(미만이라 제외). 평가는 기간 안에 제출했다
		data.rate(data.purchaseOrder(product, data.insertConsumer(), start.minusSeconds(1)), product, "cheap", start);
		data.rate(data.purchaseOrder(product, data.insertConsumer(), end), product, "cheap", start);
		// 다른 상품의 평가와 평가하지 않은 주문
		data.rate(data.purchaseOrder(other, data.insertConsumer(), kst(DAY, LocalTime.NOON)), other, "cheap", start);
		data.purchaseOrder(product, data.insertConsumer(), kst(DAY, LocalTime.NOON));

		PriceRatingCounts counts = new ProductMetricsQuery(this.jdbc).countPriceRatings(product.id(), start, end);

		assertThat(counts).isEqualTo(new PriceRatingCounts(1, 2, 0));
		assertThat(new ProductMetricsQuery(this.jdbc).countPriceRatings(UUID.randomUUID(), start, end))
			.isEqualTo(PriceRatingCounts.NONE);
	}

}
