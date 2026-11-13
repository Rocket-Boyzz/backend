package com.naeilmarket.rocket.common.idempotency;

/**
 * {@code Idempotency-Key} 헤더를 받는 쓰기 요청의 종류(공통 ADR-012). DB {@code "idempotencyRecord"."requestType"}의
 * CHECK 값과 같다. 종류를 늘리면 마이그레이션의 CHECK도 함께 바꾼다.
 */
public enum IdempotentRequestType {

	/** 진열 요청({@code POST /product-drafts/{id}/submit}). resourceId는 productReview.id. */
	PRODUCT_SUBMIT("product_submit"),

	/** 가상 주문({@code POST /virtual-orders}). resourceId는 virtualOrder.id. */
	VIRTUAL_ORDER("virtual_order"),

	/** 기업 월드컵 등록({@code POST /company/world-cups}, ROC-287). resourceId는 worldCup.id. */
	WORLD_CUP_CREATE("world_cup_create");

	private final String code;

	IdempotentRequestType(String code) {
		this.code = code;
	}

	public String code() {
		return this.code;
	}

}
