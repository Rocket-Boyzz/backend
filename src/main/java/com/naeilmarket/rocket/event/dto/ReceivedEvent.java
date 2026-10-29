package com.naeilmarket.rocket.event.dto;

import java.time.Instant;
import java.util.UUID;

import com.naeilmarket.rocket.consumer.entity.Consumer;
import com.naeilmarket.rocket.event.entity.BehaviorEventType;
import com.naeilmarket.rocket.event.entity.NewBehaviorEvent;
import com.naeilmarket.rocket.event.service.ReceivedEventParser;

/**
 * 클라이언트가 보낸 이벤트 한 건에서 읽은 값({@link ReceivedEventParser}가 검사를 마친 것). 서버가 채우는 값
 * (consumerId·ageGroup·gender·categoryId·receivedAt)은 없다. 가상 구매는 받지 않으므로(ADR-028) quantity·virtualOrderId도
 * 없다.
 */
public record ReceivedEvent(UUID id, BehaviorEventType eventType, UUID productId, int presentedPrice, Instant occurredAt) {

	/**
	 * 서버 값을 채워 저장할 이벤트로 만든다.
	 * @param consumer 토큰의 소비자(consumerId·ageGroup·gender)
	 * @param categoryId 받은 시점의 상품 세부 카테고리
	 */
	public NewBehaviorEvent toNew(Consumer consumer, int categoryId) {
		return new NewBehaviorEvent(this.id, this.eventType, consumer.getId(), this.productId, categoryId,
				consumer.getAgeGroup(), consumer.getGender(), this.presentedPrice, null, null, this.occurredAt);
	}

}
