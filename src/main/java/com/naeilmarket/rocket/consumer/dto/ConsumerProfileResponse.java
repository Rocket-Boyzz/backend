package com.naeilmarket.rocket.consumer.dto;

import java.util.UUID;

import com.naeilmarket.rocket.consumer.entity.Consumer;

/**
 * 내 계정. 연령대·성별이 가입 때 필수라 계정이 있으면 profileComplete는 항상 true다.
 */
public record ConsumerProfileResponse(UUID id, String nickname, String ageGroup, String gender,
		boolean profileComplete) {

	public static ConsumerProfileResponse from(Consumer consumer) {
		return new ConsumerProfileResponse(consumer.getId(), consumer.getNickname(),
				consumer.getAgeGroup().label(), consumer.getGender().label(), true);
	}

}
