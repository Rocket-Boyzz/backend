package com.naeilmarket.rocket.worldcup.dto;

import java.util.List;
import java.util.UUID;

/**
 * 우승 결과 저장의 202 응답(ROC-289, 공통 ADR-026). 새로 저장했으면 {@code saved}에, 같은 id가 이미 있어 저장하지 않았으면
 * {@code duplicates}에 그 id를 담는다. 결과 한 건을 받으므로 둘 중 하나만 한 개의 id를 가진다.
 */
public record WorldCupResultResponse(List<UUID> saved, List<UUID> duplicates) {

	public static WorldCupResultResponse saved(UUID id) {
		return new WorldCupResultResponse(List.of(id), List.of());
	}

	public static WorldCupResultResponse duplicate(UUID id) {
		return new WorldCupResultResponse(List.of(), List.of(id));
	}

}
