package com.naeilmarket.rocket.consumer.dto;

import java.util.UUID;

import com.naeilmarket.rocket.consumer.entity.Consumer;

public record ConsumerSummary(UUID id, String nickname, String ageGroup, String gender) {

	public static ConsumerSummary from(Consumer consumer) {
		return new ConsumerSummary(consumer.getId(), consumer.getNickname(), consumer.getAgeGroup().label(),
				consumer.getGender().label());
	}

}
