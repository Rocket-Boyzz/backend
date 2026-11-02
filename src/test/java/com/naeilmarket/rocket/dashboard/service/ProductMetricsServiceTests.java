package com.naeilmarket.rocket.dashboard.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Segments;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.CoreCounts;
import com.naeilmarket.rocket.product.entity.Product;
import com.naeilmarket.rocket.product.persistence.ProductRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 지표 서비스의 설정 검사(ROC-135)와 고객군 쿼리 호출 여부(ROC-136). 쿼리는 목으로 바꿔 SQL을 부르는지만 본다. 값 계산은 API 테스트가 본다.
 */
class ProductMetricsServiceTests {

	/** 진열 2026-10-26 10:00 KST, 오늘 2026-11-08 12:00 KST. 운영 기간 10-26 ~ 11-08. */
	private static final Instant LISTED_AT = Instant.parse("2026-10-26T01:00:00Z");

	private static final Instant NOW = Instant.parse("2026-11-08T03:00:00Z");

	private static final Instant RANGE_START = Instant.parse("2026-10-25T15:00:00Z");

	private static final Instant RANGE_END = Instant.parse("2026-11-08T15:00:00Z");

	private final UUID companyId = UUID.randomUUID();

	private final UUID productId = UUID.randomUUID();

	private final ProductMetricsQuery query = mock(ProductMetricsQuery.class);

	@ParameterizedTest(name = "[{index}] {0}")
	@ValueSource(strings = { "PT0S", "-PT1H" })
	@DisplayName("ROC-135: 전환 기간이 0 이하면 서비스를 만들 수 없다")
	void rejectsNonPositiveConversionWindow(String window) {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new ProductMetricsService(null, null, Clock.systemUTC(), Duration.parse(window),
					new SmallSampleRule(30)));
	}

	@Test
	@DisplayName("ROC-136: 데이터 없음(기간 안 조회·구매 0건)이면 고객군 SQL을 부르지 않고 segments는 세 배열이 빈 객체다")
	void noDataSkipsSegmentsQuery() {
		when(this.query.countCore(this.productId, RANGE_START, RANGE_END)).thenReturn(new CoreCounts(0, 0, 0, 0));

		ProductMetricsResponse response = service().metrics(owner(), this.productId, null, null, null);

		assertThat(response.segments()).isEqualTo(Segments.EMPTY);
		verify(this.query, never()).countSegments(any(), any(), any());
	}

	@Test
	@DisplayName("ROC-136: 운영 기간과 겹치지 않는 요청이면 고객군 SQL을 부르지 않고 segments는 세 배열이 빈 객체다")
	void noOverlapSkipsSegmentsQuery() {
		ProductMetricsResponse response = service().metrics(owner(), this.productId, "2026-10-01", "2026-10-20", null);

		assertThat(response.segments()).isEqualTo(Segments.EMPTY);
		verify(this.query, never()).countCore(any(), any(), any());
		verify(this.query, never()).countSegments(any(), any(), any());
	}

	@Test
	@DisplayName("ROC-136: 데이터가 있으면 고객군 SQL을 계산 기간(운영 기간과 겹친 KST 날짜 범위)으로 한 번 부른다")
	void dataQueriesSegmentsOnceWithCountedRange() {
		when(this.query.countCore(this.productId, RANGE_START, RANGE_END)).thenReturn(new CoreCounts(1, 0, 1, 0));
		when(this.query.countTrend(any(), any(), any(), any(), any())).thenReturn(List.of());
		when(this.query.countSegments(this.productId, RANGE_START, RANGE_END)).thenReturn(List.of());

		ProductMetricsResponse response = service().metrics(owner(), this.productId, "2026-10-01", "2026-11-30", null);

		verify(this.query).countSegments(this.productId, RANGE_START, RANGE_END);
		assertThat(response.segments().ageGroup()).hasSize(5);
	}

	private ProductMetricsService service() {
		Product product = mock(Product.class);
		when(product.getId()).thenReturn(this.productId);
		when(product.getCompanyId()).thenReturn(this.companyId);
		when(product.getListedAt()).thenReturn(LISTED_AT);
		ProductRepository products = mock(ProductRepository.class);
		when(products.findById(this.productId)).thenReturn(Optional.of(product));
		return new ProductMetricsService(products, this.query, Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofDays(7),
				new SmallSampleRule(30));
	}

	private AuthenticatedAccount owner() {
		return new AuthenticatedAccount(this.companyId, AccountRole.COMPANY);
	}

}
