package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.SegmentPoint;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Segments;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.SegmentCounts;

import static com.naeilmarket.rocket.consumer.entity.AgeGroup.FIFTIES_AND_OVER;
import static com.naeilmarket.rocket.consumer.entity.AgeGroup.THIRTIES;
import static com.naeilmarket.rocket.consumer.entity.Gender.FEMALE;
import static com.naeilmarket.rocket.consumer.entity.Gender.MALE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * ROC-136 고객군 칸 만들기: 연령대 5·성별 2·연령대×성별 10칸을 enum 선언 순서(교차는 연령대 우선)로 내보내고, SQL이 돌려주지 않은 칸은 0으로
 * 채운다(지표 정의 초안 4절). 교차 칸 이름은 {@code {연령대}·{성별}}(U+00B7)이다.
 */
class SegmentCellsTests {

	private static final SmallSampleRule RULE = new SmallSampleRule(30);

	@Test
	@DisplayName("ROC-136: 집계가 없으면 5·2·10칸이 모두 0 값·rate null이고, 순서는 enum 선언 순서(교차는 연령대 우선)다")
	void fillsAllCellsInEnumOrder() {
		Segments segments = SegmentCells.fill(List.of(), RULE);

		assertThat(segments.ageGroup()).extracting(SegmentPoint::group)
			.containsExactly("10대", "20대", "30대", "40대", "50대+");
		assertThat(segments.gender()).extracting(SegmentPoint::group).containsExactly("여", "남");
		assertThat(segments.ageGroupGender()).extracting(SegmentPoint::group)
			.containsExactly("10대·여", "10대·남", "20대·여", "20대·남", "30대·여", "30대·남",
					"40대·여", "40대·남", "50대+·여", "50대+·남");
		assertThat(segments.ageGroup()).allMatch((cell) -> cell.uniqueViewers() == 0 && cell.uniqueBuyers() == 0
				&& cell.rate() == null);
		assertThat(segments.gender()).allMatch((cell) -> cell.uniqueViewers() == 0 && cell.rate() == null);
		assertThat(segments.ageGroupGender()).allMatch((cell) -> cell.uniqueViewers() == 0 && cell.rate() == null);
	}

	@Test
	@DisplayName("ROC-136: 축마다 그 칸에 값을 넣고 rate는 고유 구매자 ÷ 고유 조회자(HALF_UP), 조회자 0·구매자 1이면 rate null이다")
	void placesCountsByAxis() {
		Segments segments = SegmentCells.fill(List.of(new SegmentCounts(THIRTIES, null, 3, 2),
				new SegmentCounts(null, MALE, 16, 1), new SegmentCounts(FIFTIES_AND_OVER, FEMALE, 0, 1),
				new SegmentCounts(THIRTIES, MALE, 2, 2)), RULE);

		assertThat(segments.ageGroup().get(2)).isEqualTo(new SegmentPoint("30대", 3, 2, new BigDecimal("0.667"), true));
		assertThat(segments.gender().get(1)).isEqualTo(new SegmentPoint("남", 16, 1, new BigDecimal("0.063"), true));
		assertThat(segments.gender().get(0)).isEqualTo(new SegmentPoint("여", 0, 0, null, true));
		assertThat(segments.ageGroupGender().get(5)).isEqualTo(new SegmentPoint("30대·남", 2, 2, BigDecimal.ONE, true));
		assertThat(segments.ageGroupGender().get(8)).isEqualTo(new SegmentPoint("50대+·여", 0, 1, null, true));
		assertThat(segments.ageGroupGender().get(4)).isEqualTo(new SegmentPoint("30대·여", 0, 0, null, true));
	}

	@Test
	@DisplayName("ROC-136: 같은 칸이 두 번 오거나 축이 없는 집계면 숨기지 않고 오류다")
	void rejectsDuplicateOrAxislessCounts() {
		assertThatIllegalStateException().isThrownBy(() -> SegmentCells
			.fill(List.of(new SegmentCounts(THIRTIES, null, 1, 0), new SegmentCounts(THIRTIES, null, 2, 0)), RULE));
		assertThatIllegalStateException()
			.isThrownBy(() -> SegmentCells.fill(List.of(new SegmentCounts(null, null, 1, 0)), RULE));
	}

	@Test
	@DisplayName("ROC-136: 데이터 없음 모양은 세 배열이 빈 객체다")
	void emptySegments() {
		assertThat(Segments.EMPTY.ageGroup()).isEmpty();
		assertThat(Segments.EMPTY.gender()).isEmpty();
		assertThat(Segments.EMPTY.ageGroupGender()).isEmpty();
	}

}
