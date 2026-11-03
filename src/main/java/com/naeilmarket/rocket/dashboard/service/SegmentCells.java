package com.naeilmarket.rocket.dashboard.service;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.naeilmarket.rocket.consumer.entity.AgeGroup;
import com.naeilmarket.rocket.consumer.entity.Gender;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.SegmentPoint;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse.Segments;
import com.naeilmarket.rocket.dashboard.persistence.ProductMetricsQuery.SegmentCounts;

/**
 * 고객군 칸 만들기(지표 정의 초안 4절). 값은 SQL이 센 것({@link SegmentCounts})을 그대로 쓰고, 여기서는 칸을 정해진 순서로 늘어놓아 SQL이
 * 돌려주지 않은 칸(이벤트가 없는 고객군)을 0으로 채운다.
 *
 * <ul>
 * <li>순서는 enum 선언 순서다({@link AgeGroup}: 10대·20대·30대·40대·50대+, {@link Gender}: 여·남). DB 정렬에 기대지 않는다.</li>
 * <li>교차는 연령대 우선(10대·여, 10대·남, 20대·여, …)이고 이름은 {@code {연령대}·{성별}}이다.</li>
 * <li>0 칸과 구매자만 있는 칸의 {@code rate}는 {@code null}이다(고유 조회자 0, {@link ConversionRate}).</li>
 * </ul>
 * 데이터 없음이면 칸을 만들지 않는 규칙({@link Segments#EMPTY})은 부르는 쪽({@link ProductMetricsService})이 정한다.
 */
final class SegmentCells {

	/** 교차 고객군 이름의 가운데 점(U+00B7 MIDDLE DOT). 화면·AI가 같은 글자로 찾으므로 비슷한 다른 점(U+2027·U+30FB)을 쓰지 않는다. */
	static final String CROSS_SEPARATOR = "\u00B7";

	private SegmentCells() {
	}

	/**
	 * @param counts SQL이 센 고객군. 한 칸이 두 번 오면 안 된다
	 * @param smallSample 칸마다 그 칸의 고유 조회자로 소표본 여부를 판단하는 규칙(ROC-137)
	 * @throws IllegalStateException 같은 칸이 두 번 오거나 연령대·성별이 모두 없는 집계가 있으면(SQL 묶음과 이 클래스의 축이 어긋났다는 뜻이라
	 * 숨기지 않는다)
	 */
	static Segments fill(List<SegmentCounts> counts, SmallSampleRule smallSample) {
		Map<AgeGroup, SegmentCounts> byAgeGroup = new EnumMap<>(AgeGroup.class);
		Map<Gender, SegmentCounts> byGender = new EnumMap<>(Gender.class);
		Map<String, SegmentCounts> byAgeGroupGender = new HashMap<>();
		for (SegmentCounts count : counts) {
			if (count.ageGroup() != null && count.gender() != null) {
				putOnce(byAgeGroupGender, crossName(count.ageGroup(), count.gender()), count);
			}
			else if (count.ageGroup() != null) {
				putOnce(byAgeGroup, count.ageGroup(), count);
			}
			else if (count.gender() != null) {
				putOnce(byGender, count.gender(), count);
			}
			else {
				throw new IllegalStateException("연령대·성별이 모두 없는 고객군 집계: " + count);
			}
		}

		List<SegmentPoint> ageGroups = new ArrayList<>();
		List<SegmentPoint> genders = new ArrayList<>();
		List<SegmentPoint> ageGroupGenders = new ArrayList<>();
		for (AgeGroup ageGroup : AgeGroup.values()) {
			ageGroups.add(point(ageGroup.label(), byAgeGroup.get(ageGroup), smallSample));
			for (Gender gender : Gender.values()) {
				String name = crossName(ageGroup, gender);
				ageGroupGenders.add(point(name, byAgeGroupGender.get(name), smallSample));
			}
		}
		for (Gender gender : Gender.values()) {
			genders.add(point(gender.label(), byGender.get(gender), smallSample));
		}
		return new Segments(List.copyOf(ageGroups), List.copyOf(genders), List.copyOf(ageGroupGenders));
	}

	private static String crossName(AgeGroup ageGroup, Gender gender) {
		return ageGroup.label() + CROSS_SEPARATOR + gender.label();
	}

	private static <K> void putOnce(Map<K, SegmentCounts> cells, K key, SegmentCounts count) {
		if (cells.putIfAbsent(key, count) != null) {
			throw new IllegalStateException("같은 고객군 집계가 두 번 왔다: " + key);
		}
	}

	private static SegmentPoint point(String group, SegmentCounts count, SmallSampleRule smallSample) {
		if (count == null) {
			return new SegmentPoint(group, 0, 0, null, smallSample.isSmallSample(0));
		}
		return new SegmentPoint(group, count.uniqueViewers(), count.uniqueBuyers(),
				ConversionRate.of(count.uniqueBuyers(), count.uniqueViewers()),
				smallSample.isSmallSample(count.uniqueViewers()));
	}

}
