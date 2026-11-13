package com.naeilmarket.rocket.event.persistence;

import java.util.List;
import java.util.UUID;

/**
 * 행동 이벤트 묶음의 저장 결과. POST /events 202 응답의 {@code saved}·{@code duplicates}가 된다(ADR-015).
 *
 * @param saved 이번에 새로 저장한 이벤트 id(요청 순서)
 * @param duplicates 이미 저장되어 있거나 묶음 안에서 반복되어 저장하지 않은 이벤트 id(요청 순서, 반복된 횟수만큼)
 */
public record BehaviorEventRecordResult(List<UUID> saved, List<UUID> duplicates) {

	public BehaviorEventRecordResult {
		saved = List.copyOf(saved);
		duplicates = List.copyOf(duplicates);
	}

}
