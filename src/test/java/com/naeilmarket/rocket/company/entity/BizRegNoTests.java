package com.naeilmarket.rocket.company.entity;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class BizRegNoTests {

	@ParameterizedTest
	@ValueSource(strings = { "1234567891", "123-45-67891", "12-3456-7891", "-1234567891-" })
	@DisplayName("하이픈을 빼고 숫자 10자리만 남긴다")
	void normalizesHyphens(String input) {
		assertThat(BizRegNo.normalize(input)).contains("1234567891");
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "123456789", "12345678912", "123456789a", "123 45 67891", "123_45_67891" })
	@DisplayName("숫자 10자리가 아니면 빈 값")
	void rejectsOtherFormats(String input) {
		assertThat(BizRegNo.normalize(input)).isEmpty();
	}

	// 검증 숫자: 앞 9자리 × 가중치 1,3,7,1,3,7,1,3,5의 합 + (9번째 자리 × 5의 십의 자리)를 10으로 나눈 나머지를
	// 10에서 뺀 값(10이면 0)이 마지막 자리다. 아래 값은 실제 사업자가 아닌 계산용 번호다.
	@ParameterizedTest
	@ValueSource(strings = { "1234567891", "9876543215", "1111111119", "5555555553", "1231231231", "1000000009",
			"1000000090", "000-00-00000" })
	@DisplayName("ROC-108: 마지막 자리가 검증 숫자와 맞으면 받는다(9번째 자리 × 5의 올림 포함)")
	void acceptsValidCheckDigit(String input) {
		assertThat(BizRegNo.normalize(input)).contains(input.replace("-", ""));
	}

	@ParameterizedTest
	@ValueSource(strings = { "1234567890", "1234567892", "123-45-67890", "9876543210", "1111111111", "1000000000" })
	@DisplayName("ROC-108: 숫자 10자리여도 마지막 자리가 검증 숫자와 다르면 빈 값")
	void rejectsWrongCheckDigit(String input) {
		assertThat(BizRegNo.normalize(input)).isEmpty();
	}

	@Test
	@DisplayName("앞 5자리만 남기고 마스킹한다")
	void masks() {
		assertThat(BizRegNo.mask("1234567891")).isEqualTo("123-45-*****");
	}

}
