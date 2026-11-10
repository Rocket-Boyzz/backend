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

	// 요구사항 FR-002는 형식(숫자 10자리)·중복만 본다. 실제 등록 여부는 국세청 진위 확인(FR-004)에서 본다.
	// 앞 4개는 검증 숫자가 맞는 번호, 나머지는 다른 번호다. 둘 다 실제 사업자가 아닌 계산용 번호다.
	@ParameterizedTest
	@ValueSource(strings = { "1234567891", "9876543215", "1000000090", "000-00-00000", "1234567890", "1234567892",
			"123-45-67890", "9876543210", "1111111111", "1000000000" })
	@DisplayName("ROC-246: 마지막 자리가 검증 숫자와 달라도 숫자 10자리면 받는다")
	void acceptsAnyCheckDigit(String input) {
		assertThat(BizRegNo.normalize(input)).contains(input.replace("-", ""));
	}

	@Test
	@DisplayName("앞 5자리만 남기고 마스킹한다")
	void masks() {
		assertThat(BizRegNo.mask("1234567891")).isEqualTo("123-45-*****");
	}

}
