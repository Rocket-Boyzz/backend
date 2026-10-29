package com.naeilmarket.rocket.contentcheck.service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 문구 검사에서 걸린 표현 하나(API 명세서 §6 {@code productCheck.hits[]}).
 *
 * @param text 원문에서 잘라 낸 걸린 부분(사이 공백 포함)
 * @param field 걸린 필드. 키워드는 {@code keywords[0]}처럼 원소 위치를 붙인다
 * @param start 원문 문자열 기준 시작 위치(UTF-16 인덱스, 포함)
 * @param end 원문 문자열 기준 끝 위치(UTF-16 인덱스, 제외)
 */
public record ContentHit(String text, String field, int start, int end) {

	/** {@code productCheck.hits}(jsonb)에 저장하고 응답에 그대로 싣는 모양. */
	public Map<String, Object> toMap() {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("text", this.text);
		map.put("field", this.field);
		map.put("start", this.start);
		map.put("end", this.end);
		return map;
	}

}
