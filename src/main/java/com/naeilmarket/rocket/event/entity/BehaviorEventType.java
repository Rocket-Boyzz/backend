package com.naeilmarket.rocket.event.entity;

import java.util.Optional;

/**
 * 행동 이벤트 종류. 저장·요청 값은 {@link #code()} 문자열 그대로다("behaviorEvent"."eventType" CHECK 제약).
 * cart_add는 저장하지만 지표에는 쓰지 않는다.
 */
public enum BehaviorEventType {

	IMPRESSION("impression"),
	PRODUCT_VIEW("product_view"),
	CART_ADD("cart_add"),
	VIRTUAL_PURCHASE("virtual_purchase");

	private final String code;

	BehaviorEventType(String code) {
		this.code = code;
	}

	public String code() {
		return this.code;
	}

	public static Optional<BehaviorEventType> fromCode(String code) {
		for (BehaviorEventType type : values()) {
			if (type.code.equals(code)) {
				return Optional.of(type);
			}
		}
		return Optional.empty();
	}

}
