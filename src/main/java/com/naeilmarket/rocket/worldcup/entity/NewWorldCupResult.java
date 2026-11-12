package com.naeilmarket.rocket.worldcup.entity;

import java.time.Instant;
import java.util.UUID;

import com.naeilmarket.rocket.consumer.entity.AgeGroup;
import com.naeilmarket.rocket.consumer.entity.Gender;

/**
 * 저장할 월드컵 우승 결과 한 건. "worldCupResult"에서 서버가 기본값으로 채우는 receivedAt을 뺀 모든 컬럼이다.
 * 소비자·연령대·성별은 서버 값(토큰·프로필)이고, 월드컵이 열려 있는지는 부르는 쪽이 확인한다. 우승 상품이 그 월드컵의
 * 후보인지는 DB의 복합 외래 키가 막는다.
 *
 * @param id 브라우저가 만든 결과 id. 같은 id는 한 번만 저장한다
 * @param worldCupId 월드컵
 * @param consumerId 토큰의 소비자 id(서버 값)
 * @param winnerProductId 우승 상품. 그 월드컵의 후보여야 한다
 * @param ageGroup 소비자의 연령대(서버 값)
 * @param gender 소비자의 성별(서버 값)
 * @param occurredAt 브라우저에서 우승을 고른 시각. DB(timestamptz) 정밀도인 마이크로초로 잘라 저장한다
 */
public record NewWorldCupResult(UUID id, UUID worldCupId, UUID consumerId, UUID winnerProductId, AgeGroup ageGroup,
		Gender gender, Instant occurredAt) {
}
