package com.naeilmarket.rocket.dashboard.service;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;

import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.KeyTargetGap;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.SegmentPoint;

/**
 * 고객군 비교값(ROC-212, 공통 ADR-058 제안, ADR 2026-11-09-key-target-comparison). 전체 대비 배수, 핵심 타깃 후보 정렬, 1·2위 전환율 차이와 근소 판정을
 * 서버가 한 번 계산한다. 대시보드 응답({@code proposed})과 AI 입력이 같은 값을 쓴다. AI 서버에 계산을 맡기지 않는다(CLAUDE.md).
 *
 * <ul>
 * <li><b>전체 대비 배수</b>({@link #ratio}): 고객군 전환율 ÷ 상품 전체 전환율. 정확한 분수를 소수 둘째 자리 HALF_UP 한 번만 반올림한다.</li>
 * <li><b>정렬</b>({@link #rank}): 핵심 타깃 후보를 화면에 보이는 전환율(소수 셋째 자리) 높은 순으로 놓고, 같으면 들어온 순서(연령대 → 성별 →
 * 연령대×성별)를 지킨다. 후보 판정({@link KeyTargetRule})은 이전과 같이 반올림 전 값으로 한다.</li>
 * <li><b>1·2위 차이</b>({@link #gap}): 정렬한 1위와 2위의 보이는 전환율끼리 뺀다(재반올림 없음). 설정 {@code rocket.dashboard.key-target-close-gap}
 * (기본 0.01 = 1%p) <b>미만이면 근소({@link Code#CLOSE})</b>, 이상이면 차이 있음({@link Code#DISTINCT})이다. 동률은 차이 0이라 근소다.</li>
 * </ul>
 * 근소 판정은 backend가 하고 AI는 코드만 읽는다.
 */
public final class KeyTargetComparison {

	/** 1·2위 차이 판정 코드. */
	public enum Code {

		/** 차이가 기준 미만(동률 포함). */
		CLOSE("close"),
		/** 차이가 기준 이상. */
		DISTINCT("distinct");

		private final String code;

		Code(String code) {
			this.code = code;
		}

		public String code() {
			return this.code;
		}

		/** 응답·AI 입력의 코드 글자가 근소({@link #CLOSE})인지. 문장을 고를 때 쓴다. */
		public static boolean isClose(String code) {
			return CLOSE.code.equals(code);
		}

	}

	/** 보이는 전환율 높은 순. 후보 칸은 고유 조회자가 1명 이상이라 전환율이 늘 있다. */
	private static final Comparator<SegmentPoint> BY_RATE_DESCENDING = Comparator.comparing(SegmentPoint::rate)
		.reversed();

	private final BigDecimal closeGap;

	/**
	 * @param closeGap 근소 판정 기준 비율(0.01 = 1%p). 0 초과 1 이하여야 한다. 0이면 동률도 근소가 되지 않고(차이 0 &lt; 0이 아니다), 1을 넘는 차이는 있을 수
	 * 없다
	 */
	public KeyTargetComparison(BigDecimal closeGap) {
		if (closeGap == null || closeGap.signum() <= 0 || closeGap.compareTo(BigDecimal.ONE) > 0) {
			throw new IllegalArgumentException("rocket.dashboard.key-target-close-gap은 0 초과 1 이하여야 한다: " + closeGap);
		}
		this.closeGap = closeGap;
	}

	/**
	 * 고객군 전환율 ÷ 상품 전체 전환율. 정확한 분수 (고객군 구매자 × 전체 조회자) ÷ (고객군 조회자 × 전체 구매자)를 소수 둘째 자리 HALF_UP 한 번만
	 * 반올림한다(끝 0 제거). 반올림한 전환율로 다시 나누지 않는다. 카테고리 대비 배수({@link CategoryBaselineRule#ratio})와 같은 식이다.
	 * @return 고객군 조회자가 0명이거나, 전체 조회자가 0명(전체 전환율 없음)이거나, 전체 구매자가 0명(전체 전환율 0)이면 {@code null}. 고객군 구매자가 0명이면 0이다
	 */
	public static BigDecimal ratio(long segmentBuyers, long segmentViewers, long overallBuyers, long overallViewers) {
		return CategoryBaselineRule.ratio(segmentBuyers, segmentViewers, overallBuyers, overallViewers);
	}

	/**
	 * 후보를 보이는 전환율 높은 순으로 놓는다. 같은 값은 들어온 순서를 지킨다(안정 정렬).
	 * @param candidates 핵심 타깃 후보 칸(연령대 → 성별 → 연령대×성별 순서). 전환율이 모두 있어야 한다
	 */
	public static List<SegmentPoint> rank(List<SegmentPoint> candidates) {
		return candidates.stream().sorted(BY_RATE_DESCENDING).toList();
	}

	/**
	 * 정렬된 후보의 1·2위 전환율 차이. 3위 이후는 보지 않는다.
	 * @param ranked {@link #rank}한 후보
	 * @return 후보가 2개 미만이면 {@code null}
	 */
	public KeyTargetGap gap(List<SegmentPoint> ranked) {
		if (ranked.size() < 2) {
			return null;
		}
		SegmentPoint first = ranked.get(0);
		SegmentPoint second = ranked.get(1);
		// 보이는 값끼리의 정확한 뺄셈이라 소수 셋째 자리를 넘지 않는다. 다시 반올림하지 않는다
		BigDecimal diff = ConversionRate.plain(first.rate().subtract(second.rate()));
		Code code = (diff.compareTo(this.closeGap) < 0) ? Code.CLOSE : Code.DISTINCT;
		return new KeyTargetGap(first.group(), second.group(), diff, code.code());
	}

	/** 근소 판정 기준 비율. 문구의 숫자("1%p")에 쓴다. */
	public BigDecimal closeGap() {
		return this.closeGap;
	}

}
