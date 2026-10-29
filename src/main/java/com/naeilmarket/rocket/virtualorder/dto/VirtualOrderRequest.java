package com.naeilmarket.rocket.virtualorder.dto;

import java.util.List;

import tools.jackson.databind.JsonNode;

/**
 * 가상 주문 요청 본문(API 명세서 §8). 가격·합계·상품명·주문자는 받지 않는다. 같은 이름의 필드를 보내도 무시하고
 * 서버가 진열 중인 상품 가격과 토큰의 계정으로 채운다.
 *
 * <p>
 * 형식 오류를 항목별로 모아 {@code details.fields}로 알려 주도록 값을 느슨한 타입으로 받고 서비스에서 검증한다.
 * {@code productId}는 uuid 형식을, {@code quantity}는 정수인지를 서비스가 확인한다(정수형으로 받으면 1.5가 1로 바뀐다).
 */
public record VirtualOrderRequest(String purchasePath, List<Item> items, String payLabel) {

	public record Item(String productId, JsonNode quantity) {
	}

}
