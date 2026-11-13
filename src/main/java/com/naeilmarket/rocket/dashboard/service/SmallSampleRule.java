package com.naeilmarket.rocket.dashboard.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 소표본 판정(지표 정의 초안 ROC-157 5.1절, BR-009, ADR-016, ADR 2026-11-02-dashboard-small-sample). 고유 조회자가 기준값 <b>미만</b>이면
 * 소표본이다. 정확히 기준값이면 소표본이 아니다.
 *
 * <ul>
 * <li>기준값은 설정 {@code rocket.dashboard.small-sample-viewers}(기본 30명)다. 30명은 팀 합의 전 제안값이라(ADR-016) 코드에 두지 않는다.
 * 바꾸면 지표 정의 문서와 ai 저장소의 경계 테스트 데이터(29·30·31명)도 고친다.</li>
 * <li>상품 전체({@code core}), 추이의 각 칸, 각 고객군(ROC-136)에 따로 적용하고, 모두 이 규칙을 쓴다.</li>
 * <li>판단하는 값은 고유 조회자 수뿐이다. 조회 수·구매 수는 보지 않는다. 조회자 0명도 소표본이다(초안 4절: 0명 고객군은
 * {@code smallSample} true).</li>
 * </ul>
 * 서버만 판정한다. AI 서버에 맡기지 않는다(CLAUDE.md, AIR-009).
 */
@Component
public final class SmallSampleRule {

	private final int minViewers;

	/**
	 * @param minViewers 소표본이 아니려면 필요한 최소 고유 조회자 수. 1 이상이어야 한다(0 이하면 조회자 0명도 소표본이 아니게 되어 초안 4절과
	 * 맞지 않으므로 기동하지 않는다)
	 */
	public SmallSampleRule(@Value("${rocket.dashboard.small-sample-viewers}") int minViewers) {
		if (minViewers < 1) {
			throw new IllegalArgumentException("rocket.dashboard.small-sample-viewers는 1 이상이어야 한다: " + minViewers);
		}
		this.minViewers = minViewers;
	}

	/** 고유 조회자가 기준값 미만이면 {@code true}. */
	public boolean isSmallSample(long uniqueViewers) {
		return uniqueViewers < this.minViewers;
	}

	/** 기준값. 표본 단계·핵심 타깃(ROC-138)이 같은 경계를 쓰고, 판정 카드 문장의 숫자("30명 미만")를 만든다. */
	public int minViewers() {
		return this.minViewers;
	}

}
