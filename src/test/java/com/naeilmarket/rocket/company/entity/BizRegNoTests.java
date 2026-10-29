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

	@Test
	@DisplayName("앞 5자리만 남기고 마스킹한다")
	void masks() {
		assertThat(BizRegNo.mask("1234567891")).isEqualTo("123-45-*****");
	}

}
