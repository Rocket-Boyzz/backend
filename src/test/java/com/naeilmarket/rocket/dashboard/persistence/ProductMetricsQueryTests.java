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
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.CoreCounts;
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

}
