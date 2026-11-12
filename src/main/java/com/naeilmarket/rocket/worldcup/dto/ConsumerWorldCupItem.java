package com.naeilmarket.rocket.worldcup.dto;

import java.util.UUID;

/**
 * 소비자에게 보이는 월드컵 한 건(ROC-288, 공통 ADR-070 제안, ADR 2026-11-12-consumer-world-cup-api). 참여 가능 목록의
 * 항목이고 상세 응답도 이 필드를 그대로 가진다.
 *
 * <p>
 * 주최자(운영자·기업)와 기업 정보, 상태, 시각, 완료 수는 싣지 않는다(BR-003, Jira ROC-288 최신 본문이 organizer를 뺐다).
 * {@code description}은 없으면 {@code null}이고 키는 빼지 않는다(기업 월드컵 응답과 같다). {@code roundSize}는 후보 수와
 * 같은 8로 고정이다.
 */
public record ConsumerWorldCupItem(UUID id, String title, String description, int roundSize) {

	/** 월드컵의 후보는 정확히 8개이고 8강으로 시작한다(공통 ADR-070). */
	public static final int ROUND_SIZE = 8;

	public static ConsumerWorldCupItem of(UUID id, String title, String description) {
		return new ConsumerWorldCupItem(id, title, description, ROUND_SIZE);
	}

}
