package com.naeilmarket.rocket.event;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

import com.naeilmarket.rocket.consumer.Consumer;

/**
 * 클라이언트가 보낸 이벤트 한 건에서 읽은 값. 서버가 채우는 값(consumerId·ageGroup·gender·categoryId·receivedAt)은 없다.
 */
record ReceivedEvent(UUID id, BehaviorEventType eventType, UUID productId, int presentedPrice, Integer quantity,
		UUID virtualOrderId, Instant occurredAt) {

	static List<ReceivedEvent> parseAll(JsonNode events) {
		List<ReceivedEvent> received = new ArrayList<>();
		for (JsonNode event : events) {
			BehaviorEventType type = BehaviorEventType.fromCode(event.get("eventType").asString()).orElseThrow();
			boolean purchase = type == BehaviorEventType.VIRTUAL_PURCHASE;
			received.add(new ReceivedEvent(UUID.fromString(event.get("id").asString()), type,
					UUID.fromString(event.get("productId").asString()), event.get("presentedPrice").intValue(),
					purchase ? event.get("quantity").intValue() : null,
					purchase ? UUID.fromString(event.get("virtualOrderId").asString()) : null,
					Instant.parse(event.get("occurredAt").asString())));
		}
		return received;
	}

	NewBehaviorEvent toNew(Consumer consumer, int categoryId) {
		return new NewBehaviorEvent(this.id, this.eventType, consumer.getId(), this.productId, categoryId,
				consumer.getAgeGroup(), consumer.getGender(), this.presentedPrice, this.quantity, this.virtualOrderId,
				this.occurredAt);
	}

}
