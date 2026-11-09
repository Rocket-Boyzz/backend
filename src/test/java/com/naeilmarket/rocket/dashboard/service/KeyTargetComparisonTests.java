package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.KeyTargetGap;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.SegmentPoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * ROC-212 고객군 비교값(공통 ADR-058 제안)의 계산 규칙을 SQL 없이 손계산 값으로 본다: 전체 대비 배수, 후보 정렬, 1·2위 차이와 근소 판정. 대시보드 응답과 AI 입력까지
 * 거친 값은 {@code ProposedMetricsBuilderTests}·{@code InsightInputApiTests}가 본다.
 *
 * <p>
 * 이 동작의 TC 시나리오는 아직 {@code .feature}에 없다(TC 시나리오 없음: ROC-212).
 */
class KeyTargetComparisonTests {

	private final KeyTargetComparison comparison = new KeyTargetComparison(new BigDecimal("0.01"));

	// ===== 전체 대비 배수 =====

	@Test
	@DisplayName("ROC-212: 배수 = (고객군 구매자 × 전체 조회자) ÷ (고객군 조회자 × 전체 구매자). 소수 둘째 자리 HALF_UP, 끝 0 제거")
	void ratioFollowsExactFraction() {
		// 손계산. 고객군 50/200(0.25), 전체 100/1000(0.1): 50 × 1000 ÷ (200 × 100) = 50000 ÷ 20000 = 2.5
		assertThat(KeyTargetComparison.ratio(50, 200, 100, 1000)).isEqualTo(new BigDecimal("2.5"));
		// 고객군 5/100, 전체 100/1000: 5 × 1000 ÷ (100 × 100) = 5000 ÷ 10000 = 0.5
		assertThat(KeyTargetComparison.ratio(5, 100, 100, 1000)).isEqualTo(new BigDecimal("0.5"));
		// 고객군 100/200, 전체 100/1000: 100 × 1000 ÷ (200 × 100) = 5 (정수는 지수 표기 없이 5)
		assertThat(KeyTargetComparison.ratio(100, 200, 100, 1000).toString()).isEqualTo("5");
		// 고객군 1000/1000, 전체 100/1000: 10 → 1E+1이 아니라 10
		assertThat(KeyTargetComparison.ratio(1000, 1000, 100, 1000).toString()).isEqualTo("10");
	}

	@Test
	@DisplayName("ROC-212: 배수는 보이는 전환율(소수 셋째 자리)로 나누지 않고 정확한 분수로 한 번만 반올림한다")
	void ratioDoesNotUseRoundedRates() {
		// 고객군 1/3(보이는 값 0.333), 전체 1/6(보이는 값 0.167). 정확한 분수: 1 × 6 ÷ (3 × 1) = 2.
		// 보이는 값으로 나누면 0.333 ÷ 0.167 = 1.994... → 1.99라서 값이 달라진다.
		assertThat(KeyTargetComparison.ratio(1, 3, 1, 6)).isEqualTo(new BigDecimal("2"));
	}

	@Test
	@DisplayName("ROC-212: 반올림 경계 - 1.005는 올려 1.01, 1.0045는 내려 1")
	void ratioRoundsHalfUpOnce() {
		// 고객군 201/1000, 전체 6000/30000(0.2): 201 × 30000 ÷ (1000 × 6000) = 6,030,000 ÷ 6,000,000 = 1.005 → 1.01
		assertThat(KeyTargetComparison.ratio(201, 1000, 6000, 30000)).isEqualTo(new BigDecimal("1.01"));
		// 고객군 2009/10000: 2009 × 30000 ÷ (10000 × 6000) = 60,270,000 ÷ 60,000,000 = 1.0045 → 1
		assertThat(KeyTargetComparison.ratio(2009, 10000, 6000, 30000)).isEqualTo(new BigDecimal("1"));
		// 고객군 구매자 0명: 0 ÷ (200 × 100) = 0. 값이 없는 것이 아니라 0배다
		assertThat(KeyTargetComparison.ratio(0, 200, 100, 1000).signum()).isZero();
		assertThat(KeyTargetComparison.ratio(0, 200, 100, 1000)).isNotNull();
	}

	@Test
	@DisplayName("ROC-212: 고객군 조회자 0명, 전체 조회자 0명, 전체 구매자 0명이면 값이 없다(null)")
	void ratioIsNullWithoutValue() {
		assertThat(KeyTargetComparison.ratio(0, 0, 100, 1000)).isNull();
		// 구매자만 있고 조회자가 없는 칸도 값이 없다
		assertThat(KeyTargetComparison.ratio(3, 0, 100, 1000)).isNull();
		// 전체 전환율이 없다(전체 조회자 0명)
		assertThat(KeyTargetComparison.ratio(5, 100, 0, 0)).isNull();
		// 전체 전환율이 0이다(전체 구매자 0명)
		assertThat(KeyTargetComparison.ratio(5, 100, 0, 1000)).isNull();
	}

	// ===== 정렬 =====

	@Test
	@DisplayName("ROC-212: 후보는 전환율 높은 순이고, 같으면 들어온 순서(연령대 → 성별 → 교차)를 지킨다")
	void rankSortsByRateDescendingAndKeepsOrderOnTies() {
		SegmentPoint age20 = point("20대", "0.5");
		SegmentPoint age30 = point("30대", "0.7");
		SegmentPoint female = point("여", "0.5");
		SegmentPoint cross = point("30대·여", "0.7");

		List<SegmentPoint> ranked = KeyTargetComparison.rank(List.of(age20, age30, female, cross));

		// 0.7(30대, 30대·여), 0.5(20대, 여): 같은 값 안에서는 들어온 순서 그대로
		assertThat(ranked).containsExactly(age30, cross, age20, female);
	}

	@Test
	@DisplayName("ROC-212: 정렬은 보이는 값(소수 셋째 자리)으로 비교하고 끝 0 표기 차이(0.5와 0.500)는 같은 값이다")
	void rankComparesNumericValue() {
		SegmentPoint first = point("20대", "0.500");
		SegmentPoint second = point("30대", "0.5");

		assertThat(KeyTargetComparison.rank(List.of(first, second))).containsExactly(first, second);
		assertThat(KeyTargetComparison.rank(List.of(second, first))).containsExactly(second, first);
	}

	@Test
	@DisplayName("ROC-212: 후보가 없으면 빈 목록이다")
	void rankOfNothing() {
		assertThat(KeyTargetComparison.rank(List.of())).isEmpty();
	}

	// ===== 1·2위 차이와 근소 판정 =====

	@Test
	@DisplayName("ROC-212: 1위 0.542, 2위 0.541이면 차이 0.001로 근소(close)다")
	void closeWhenDifferenceIsTiny() {
		KeyTargetGap gap = this.comparison.gap(List.of(point("20대", "0.542"), point("30대", "0.541")));

		// 손계산: 0.542 − 0.541 = 0.001
		assertThat(gap).isEqualTo(new KeyTargetGap("20대", "30대", new BigDecimal("0.001"), "close"));
	}

	@Test
	@DisplayName("ROC-212: 차이가 정확히 0.010이면 기준 1%p 이상이라 차이 있음(distinct)이고, 0.009는 근소다")
	void differenceAtThresholdIsDistinct() {
		// 손계산: 0.550 − 0.540 = 0.010 → 기준 0.01 이상 → distinct. 끝 0은 지워 0.01이다
		KeyTargetGap atThreshold = this.comparison.gap(List.of(point("20대", "0.55"), point("30대", "0.54")));
		// 손계산: 0.549 − 0.540 = 0.009 < 0.01 → close
		KeyTargetGap below = this.comparison.gap(List.of(point("20대", "0.549"), point("30대", "0.54")));
		// 손계산: 0.551 − 0.540 = 0.011 ≥ 0.01 → distinct
		KeyTargetGap above = this.comparison.gap(List.of(point("20대", "0.551"), point("30대", "0.54")));

		assertThat(atThreshold.diff().toString()).isEqualTo("0.01");
		assertThat(atThreshold.code()).isEqualTo("distinct");
		assertThat(below.diff().toString()).isEqualTo("0.009");
		assertThat(below.code()).isEqualTo("close");
		assertThat(above.diff().toString()).isEqualTo("0.011");
		assertThat(above.code()).isEqualTo("distinct");
	}

	@Test
	@DisplayName("ROC-212: 동률이면 차이 0이고 근소(close)다. 순서는 들어온 순서라 1위·2위 이름도 그대로다")
	void tieIsCloseWithZeroDifference() {
		KeyTargetGap gap = this.comparison.gap(List.of(point("20대", "0.7"), point("30대·여", "0.7")));

		assertThat(gap.first()).isEqualTo("20대");
		assertThat(gap.second()).isEqualTo("30대·여");
		assertThat(gap.diff().toString()).isEqualTo("0");
		assertThat(gap.code()).isEqualTo("close");
	}

	@Test
	@DisplayName("ROC-212: 1·2위만 비교한다. 3위가 얼마나 낮아도 차이에 영향이 없다")
	void onlyTopTwoAreCompared() {
		KeyTargetGap gap = this.comparison.gap(List.of(point("20대", "0.6"), point("30대", "0.595"), point("여", "0.2")));

		// 손계산: 0.600 − 0.595 = 0.005 < 0.01 → close
		assertThat(gap).isEqualTo(new KeyTargetGap("20대", "30대", new BigDecimal("0.005"), "close"));
	}

	@Test
	@DisplayName("ROC-212: 후보가 0개이거나 1개면 차이가 없다(null)")
	void noGapWithFewerThanTwoCandidates() {
		assertThat(this.comparison.gap(List.of())).isNull();
		assertThat(this.comparison.gap(List.of(point("20대", "0.6")))).isNull();
	}

	@Test
	@DisplayName("ROC-212: 기준은 설정값이다(0.015면 차이 0.014는 근소, 0.015는 차이 있음)")
	void thresholdFollowsSetting() {
		KeyTargetComparison custom = new KeyTargetComparison(new BigDecimal("0.015"));

		assertThat(custom.gap(List.of(point("20대", "0.55"), point("30대", "0.536"))).code()).isEqualTo("close");
		assertThat(custom.gap(List.of(point("20대", "0.55"), point("30대", "0.535"))).code()).isEqualTo("distinct");
		assertThat(custom.closeGap()).isEqualByComparingTo("0.015");
	}

	@Test
	@DisplayName("ROC-212: 기준은 0 초과 1 이하여야 한다(0이면 동률이 근소가 되지 않는다)")
	void thresholdMustBeInRange() {
		assertThatIllegalArgumentException().isThrownBy(() -> new KeyTargetComparison(null));
		assertThatIllegalArgumentException().isThrownBy(() -> new KeyTargetComparison(BigDecimal.ZERO))
			.withMessageContaining("rocket.dashboard.key-target-close-gap");
		assertThatIllegalArgumentException().isThrownBy(() -> new KeyTargetComparison(new BigDecimal("-0.01")));
		assertThatIllegalArgumentException().isThrownBy(() -> new KeyTargetComparison(new BigDecimal("1.01")));
		assertThat(new KeyTargetComparison(BigDecimal.ONE).closeGap()).isEqualByComparingTo("1");
		assertThat(new KeyTargetComparison(new BigDecimal("0.001")).closeGap()).isEqualByComparingTo("0.001");
	}

	private static SegmentPoint point(String group, String rate) {
		return new SegmentPoint(group, 100, 50, new BigDecimal(rate), false);
	}

}
