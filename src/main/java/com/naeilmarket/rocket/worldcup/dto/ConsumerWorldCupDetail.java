package com.naeilmarket.rocket.worldcup.dto;

import java.util.List;
import java.util.UUID;

/**
 * 소비자 월드컵 상세(대진). 월드컵 필드({@link ConsumerWorldCupItem})와 후보 8개를 준다. {@code candidates}는 요청마다 서버가 무작위로
 * 섞은 순서이고, 앞의 두 후보가 첫 경기다(공통 ADR-070).
 */
public record ConsumerWorldCupDetail(UUID id, String title, String description, int roundSize,
		List<ConsumerWorldCupCandidate> candidates) {

	public static ConsumerWorldCupDetail of(ConsumerWorldCupItem item, List<ConsumerWorldCupCandidate> candidates) {
		return new ConsumerWorldCupDetail(item.id(), item.title(), item.description(), item.roundSize(), candidates);
	}

}
