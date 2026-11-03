package com.naeilmarket.rocket.common.web;

import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.node.DecimalNode;

/**
 * JSON 숫자를 입력한 글자 그대로의 {@link java.math.BigDecimal}({@link DecimalNode})로 읽고, 숫자가 아닌 값은 그대로 트리로 읽는다.
 *
 * <p>
 * 기본 {@link JsonNode} 읽기는 소수를 double로 바꿔 {@code 1.0000000000000000001}이 {@code 1}이 되고 {@code 1e400}이 무한대가 된다.
 * 소수 자릿수·상한을 검사하는 값(수정본 {@code totalAmount}, ROC-180)이 입력과 다른 값으로 검사되지 않게 한다. 형식 검사는 받는 쪽이
 * 한다(숫자가 아니면 그 노드 그대로 넘긴다). JSON {@code null}은 Jackson이 이 클래스를 부르지 않고 Java {@code null}로 넘긴다.
 */
public class ExactDecimalNodeDeserializer extends ValueDeserializer<JsonNode> {

	@Override
	public JsonNode deserialize(JsonParser p, DeserializationContext ctxt) throws JacksonException {
		if (p.currentToken() != null && p.currentToken().isNumeric()) {
			return DecimalNode.valueOf(p.getDecimalValue());
		}
		return ctxt.readTree(p);
	}

}
