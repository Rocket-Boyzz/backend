package com.naeilmarket.rocket.worldcup.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * 기업 월드컵 한 건(ROC-287, 공통 ADR-070 제안). 등록·내 월드컵 목록·내리기가 같은 모양을 쓴다.
 *
 * <p>
 * {@code description}은 없으면 {@code null}이고 키는 빼지 않는다. {@code closedAt}은 진행 중이면 {@code null}이다
 * ({@code status}와 함께 바뀐다, V13 CHECK). {@code completedCount}는 이 월드컵의 우승 결과({@code worldCupResult}) 행 수로,
 * 같은 소비자가 여러 번 마친 것도 각각 센다. 시각은 ISO 8601 UTC다.
 */
public record CompanyWorldCupItem(UUID id, String title, String description, String status, Instant createdAt,
		Instant closedAt, long completedCount) {

	/**
	 * 방금 만든 월드컵의 응답. 같은 키로 다시 보낸 요청에도 처음과 같은 본문을 주려고, 그 사이에 닫혔거나 결과가 쌓였더라도 만든 직후의
	 * 값(진행 중·닫은 시각 없음·완료 0)으로 만든다.
	 */
	public CompanyWorldCupItem asJustCreated() {
		return new CompanyWorldCupItem(this.id, this.title, this.description, "open", this.createdAt, null, 0);
	}

}
