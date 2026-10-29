package com.naeilmarket.rocket.event.entity;

import java.time.Instant;
import java.util.UUID;

import com.naeilmarket.rocket.consumer.entity.AgeGroup;
import com.naeilmarket.rocket.consumer.entity.Gender;
import com.naeilmarket.rocket.event.persistence.BehaviorEventRecorder;

/**
 * 저장할 행동 이벤트 한 건. "behaviorEvent"에서 서버가 기본값으로 채우는 receivedAt을 뺀 모든 컬럼이다.
 * 필수값 검사와 서버 값(consumerId·ageGroup·gender·categoryId) 채우기는 부르는 쪽이 끝낸 상태여야 한다.
 * 참조하는 상품·카테고리·가상 주문이 있는지와 가상 주문이 그 소비자의 것인지도 부르는 쪽이 확인한다
 * ({@link BehaviorEventRecorder} 참고).
 *
 * @param id 브라우저가 만든 이벤트 id. 같은 id는 한 번만 저장한다(ADR-005·ADR-015)
 * @param consumerId 토큰의 소비자 id(서버 값)
 * @param categoryId 상품의 세부 카테고리(서버 값)
 * @param ageGroup 소비자의 연령대(서버 값)
 * @param gender 소비자의 성별(서버 값)
 * @param presentedPrice 화면에 제시한 가격(원)
 * @param quantity 가상 구매일 때만 1~99, 그 밖에는 {@code null}
 * @param virtualOrderId 가상 구매일 때만 가상 주문 id, 그 밖에는 {@code null}
 * @param occurredAt 브라우저에서 행동이 일어난 시각. DB(timestamptz) 정밀도인 마이크로초로 잘라 저장한다
 */
public record NewBehaviorEvent(UUID id, BehaviorEventType eventType, UUID consumerId, UUID productId, int categoryId,
		AgeGroup ageGroup, Gender gender, int presentedPrice, Integer quantity, UUID virtualOrderId,
		Instant occurredAt) {
}
